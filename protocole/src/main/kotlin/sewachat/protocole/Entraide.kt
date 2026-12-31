package sewachat.protocole

/** Les règles de l'entraide, appliquées à l'identique par le serveur et par le téléphone qui aide. */
object Entraide {
    /** SMS relayés par jour et par carte SIM. */
    const val LIMITE_MAX = 70
    const val LIMITE_DEFAUT = 50
    const val PAR_HEURE = 20

    /** Au-delà, un relais s'arrête, SMS personnels compris. */
    const val TOTAL_PAR_JOUR = 200
    const val DESTINATAIRES_PAR_JOUR = 5

    /** SMS qu'un même expéditeur peut demander chaque jour à des inconnus. */
    const val INCONNUS_PAR_JOUR = 30

    const val PROCHE_COMMUN = 0
    const val PROCHE_EXPEDITEUR = 1
    const val INCONNU = 2

    /** Les limites en vigueur. Le serveur peut les baisser, jamais dépasser celles écrites ici : le téléphone garde le dernier mot. */
    data class Limites(
        val parJour: Int = LIMITE_MAX,
        val parHeure: Int = PAR_HEURE,
        val totalParJour: Int = TOTAL_PAR_JOUR,
        val destinatairesParJour: Int = DESTINATAIRES_PAR_JOUR,
    ) {
        fun prudentes() = Limites(minOf(parJour, LIMITE_MAX), minOf(parHeure, PAR_HEURE), minOf(totalParJour, TOTAL_PAR_JOUR), minOf(destinatairesParJour, DESTINATAIRES_PAR_JOUR))
    }

    /** Ce qu'une carte SIM a déjà envoyé. [dejaAide] : le destinataire a déjà été aidé aujourd'hui par cette carte. */
    data class Compteurs(
        val limite: Int,
        val relayesJour: Int = 0,
        val relayesHeure: Int = 0,
        val personnelsJour: Int = 0,
        val destinatairesJour: Int = 0,
        val dejaAide: Boolean = false,
    )

    /** Nombre de SMS que cette carte peut encore envoyer pour ce destinataire : tout de suite, ou d'ici à la fin de sa journée. */
    fun capacite(c: Compteurs, toutDeSuite: Boolean = true, l: Limites = Limites()): Int {
        if (!c.dejaAide && c.destinatairesJour >= l.destinatairesParJour) return 0
        return maxOf(
            0,
            minOf(
                minOf(c.limite, l.parJour) - c.relayesJour,
                if (toutDeSuite) l.parHeure - c.relayesHeure else l.parJour,
                l.totalParJour - c.relayesJour - c.personnelsJour,
            ),
        )
    }

    data class Candidat<T>(val relais: T, val distance: Int, val memeOperateur: Boolean, val capacite: Int) {
        val rang get() = 2 * distance + if (memeOperateur) 0 else 1
    }

    /**
     * Confie [n] SMS, la famille d'abord et au moins de personnes possible.
     * [resteInconnus] : SMS que l'expéditeur peut encore demander à des inconnus. Null si tout ne peut pas être confié.
     */
    fun <T> repartir(n: Int, candidats: List<Candidat<T>>, resteInconnus: Int = INCONNUS_PAR_JOUR): List<Pair<T, Int>>? {
        var reste = n
        var inconnus = maxOf(0, resteInconnus)
        val parts = ArrayList<Pair<T, Int>>()
        for (c in candidats.sortedWith(compareBy({ it.rang }, { -it.capacite }))) {
            if (reste == 0) break
            val part = minOf(reste, if (c.distance == INCONNU) minOf(c.capacite, inconnus) else c.capacite)
            if (part <= 0) continue
            if (c.distance == INCONNU) inconnus -= part
            reste -= part
            parts += c.relais to part
        }
        return parts.takeIf { reste == 0 }
    }

    /** SMS que ces relais peuvent envoyer ensemble. */
    fun <T> total(candidats: List<Candidat<T>>, resteInconnus: Int = INCONNUS_PAR_JOUR) =
        candidats.filter { it.distance != INCONNU }.sumOf { it.capacite } +
            minOf(maxOf(0, resteInconnus), candidats.filter { it.distance == INCONNU }.sumOf { it.capacite })

    /**
     * Comme [repartir], mais un message trop long pour partir en une fois part en plusieurs heures,
     * à condition que les relais puissent l'envoyer entièrement dans la journée.
     */
    fun <T> repartirParEtapes(n: Int, toutDeSuite: List<Candidat<T>>, aujourdhui: List<Candidat<T>>, resteInconnus: Int = INCONNUS_PAR_JOUR): List<Pair<T, Int>>? =
        repartir(n, toutDeSuite, resteInconnus)
            ?: if (total(aujourdhui, resteInconnus) < n) null else repartir(total(toutDeSuite, resteInconnus), toutDeSuite, resteInconnus)

    /** SMS de parité envoyés d'office. Une reprise reste possible : la parité est faible. */
    fun parite(k: Int) = if (k <= 1) 0 else if (k <= 16) 1 else 2

    /** Temps laissé à un relais pour confirmer un lot de [n] SMS, en ms. */
    fun delai(n: Int) = 45_000L + 2_100L * n
}

/** Un message découpé, prêt à être confié au serveur. */
class Depot(
    /** Calculé de la même façon par les deux téléphones : le destinataire peut le désigner sans que rien ne voyage dans les SMS. */
    val id: ByteArray,
    val destinataire: ByteArray,
    val k: Int,
    /** SMS à envoyer d'office ; les suivants sont une réserve. */
    val aEnvoyer: Int,
    val engagement: ByteArray,
    /** SMS complets, dans l'ordre de leur rang. */
    val fragments: List<ByteArray>,
)

/** Les 6 octets qui désignent l'expéditeur d'un SMS relayé, sans rien apprendre à l'opérateur. */
object Marquage {
    const val TAILLE = 6

    /** Octets de message dans un SMS relayé. Secours 1 atteint tous les téléphones ; Secours 2 sert si un opérateur le bloque. */
    const val UTILE = 118
    const val UTILE_REDUIT = 106

    fun utile(t: Transport) = t.capacite - TAILLE

    /** Retire l'octet nul qu'un transport texte peut ajouter à un SMS plus court que lui. */
    internal fun sansBourrage(d: ByteArray): ByteArray =
        if ((d.size == UTILE + TAILLE + 1 || d.size == UTILE_REDUIT + TAILLE + 1) && d.last() == 0.toByte()) d.copyOf(d.size - 1) else d
}
