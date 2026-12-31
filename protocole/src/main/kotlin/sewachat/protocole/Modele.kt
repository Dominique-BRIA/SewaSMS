package sewachat.protocole

enum class Mode(val k: Int) {
    APERCU(8), ECONOMIQUE(16), NORMALE(32), DETAILLEE(64);

    companion object {
        fun parK(k: Int) = entries.firstOrNull { it.k == k }
    }
}

/**
 * NOUVEAU : aucun échange encore. ATTENTE : notre clé est partie, l'autre téléphone n'a pas répondu.
 * Dans ces deux états, rien n'est bloqué : les textes partent en SMS ordinaires et les photos sans chiffrement.
 * Les téléphones se relient seuls dès que l'autre répond.
 */
enum class EtatContact { NOUVEAU, ATTENTE, NON_VERIFIE, VERIFIE, SUSPENDU }

data class Contact(
    val numero: String,
    val nom: String,
    val etat: EtatContact,
    /** Dernier envoi de notre clé. 0 : en cours d'envoi. -1 : refusé par le réseau, elle repartira avec le prochain message. */
    val dateCle: Long = 0,
    val nbCles: Int = 0,
    val clePublique: ByteArray? = null,
    val cleEnAttente: ByteArray? = null,
    val compteurEnAttente: Long = 0,
    /** Dernière fois que les deux téléphones ont échangé leurs clés. */
    val dateLiaison: Long = 0,
    val moitieCode: String? = null,
    val compteurEnvoi: Long = 0,
    val compteurReception: Long = 0,
    val tauxPerte: Double = 0.03,
    val transport: Transport = Transport.BINAIRE,
    /** La preuve, reçue de ce contact, que nous sommes l'un de ses proches. Elle se présente au serveur. */
    val attestation: ByteArray? = null,
    /** Date d'envoi de la nôtre, ou 0. */
    val dateAttestation: Long = 0,
    /** Plus rien de ce contact n'est reçu sur ce téléphone. */
    val bloque: Boolean = false,
) {
    val peutEcrire get() = etat == EtatContact.NON_VERIFIE || etat == EtatContact.VERIFIE

    /** Faux pour un numéro court ou un expéditeur en lettres (opérateur, banque) : ni clé, ni photo, ni voix. */
    val telephone get() = numero.startsWith("+") && numero.length >= 9

    /**
     * Le mode d'envoi des photos et des voix. Sans réponse de l'autre téléphone, on ne sait pas si le mode standard lui parvient :
     * on prend celui qui voyage comme un SMS ordinaire.
     */
    val voie get() = if (peutEcrire || transport != Transport.BINAIRE) transport else Transport.UNICODE

    /** Faux si les codes étaient différents, tant que l'échange n'est pas refait, et pour un expéditeur en lettres. */
    val peutComposer get() = etat != EtatContact.SUSPENDU && numero.none { it.isLetter() }

    /** Un contact vérifié a changé de téléphone ou réinstallé l'application : l'utilisateur doit le savoir avant de continuer. */
    val cleChangee get() = cleEnAttente != null && clePublique != null && !cleEnAttente.contentEquals(clePublique)
}

enum class Genre { TEXTE, IMAGE, VOIX }

/**
 * ENVOYE : SMS ordinaire confié au réseau. NON_CONFIRME : tout est parti, l'autre téléphone n'a pas accusé réception.
 * ILLISIBLE : reçu, mais chiffré avec une clé que ce téléphone n'a plus.
 * CONFIE : déposé au serveur, des téléphones vont l'envoyer. RELAYE : ils ont tout envoyé.
 */
enum class EtatMessage { ATTENTE, EN_COURS, RECU, NON_CONFIRME, NON_ENVOYE, ANNULE, ARRIVE, ENVOYE, ILLISIBLE, CONFIE, RELAYE }

/** Ce que le serveur annonce à propos d'un message confié. */
enum class SuiviRelais { CONFIE, ENVOYE, RECU, REFUSE, EXPIRE }

/** Ce qui est arrivé à un message après son envoi. */
enum class Changement {
    AUCUN, MODIF_EN_COURS, MODIFIE, MODIF_ECHEC, SUPPR_EN_COURS, SUPPRIME, SUPPR_ECHEC;

    val supprime get() = this >= SUPPR_EN_COURS
    val echec get() = this == MODIF_ECHEC || this == SUPPR_ECHEC
}

enum class EtatNette { AUCUNE, DEMANDEE, OBTENUE, INDISPONIBLE }

data class Message(
    val id: Long = 0,
    val numero: String,
    val recu: Boolean,
    val genre: Genre,
    val texte: String = "",
    /** Nom du fichier de l'image ou de la voix compressée. */
    val image: String? = null,
    val mode: Mode? = null,
    val modeMax: Mode? = null,
    val etat: EtatMessage,
    val nette: EtatNette = EtatNette.AUCUNE,
    val nbDemandes: Int = 0,
    val dateDemande: Long = 0,
    val compteur: Long = 0,
    val date: Long,
    val lu: Boolean = true,
    /** Échangé sans chiffrement. */
    val clair: Boolean = false,
    val changement: Changement = Changement.AUCUN,
    /** Durée d'un message vocal, en ms. */
    val duree: Int = 0,
) {
    /** Un SMS ordinaire : une fois reçu, il ne peut plus être modifié ni effacé à distance. */
    val ordinaire get() = clair && genre == Genre.TEXTE
}

enum class EtatTransfert { A_PREPARER, ENVOI, ATTENTE, TERMINE, NON_CONFIRME, ECHEC, ANNULE, RECEPTION }

data class Transfert(
    val id: Long = 0,
    val numero: String,
    val idMessage: Long? = null,
    val sortant: Boolean,
    val type: TypeTrame,
    /** Version nette envoyée en réponse à une demande. */
    val reponse: Boolean = false,
    val compteur: Long,
    val k: Int,
    val taille: Int,
    val transport: Transport,
    val etat: EtatTransfert,
    val bloc: ByteArray? = null,
    /** Prochain SMS à envoyer, et rang auquel l'envoi s'arrête. */
    val prochain: Int = 0,
    val objectif: Int = 0,
    val nbRelances: Int = 0,
    val derniereRequete: Int = 0,
    val refus: Int = 0,
    val recus: Int = 0,
    val rangMax: Int = 0,
    val echeance: Long = 0,
    val date: Long,
    val derniereActivite: Long = date,
    /** Un envoi par Internet seulement : s'il échoue, le message part en SMS. */
    val internet: Boolean = false,
) {
    /** Un SMS ordinaire : [bloc] contient son texte. */
    val ordinaire get() = k == 0
    val clair get() = ordinaire || type.clair
    val actif get() = etat == EtatTransfert.A_PREPARER || etat == EtatTransfert.ENVOI ||
        etat == EtatTransfert.ATTENTE || etat == EtatTransfert.RECEPTION
}

data class Controle(val id: Long = 0, val numero: String, val transport: Transport, val octets: ByteArray, val refus: Int = 0)

enum class EtatMesure { ENVOI, ATTENTE, TERMINEE, SANS_REPONSE, ECHEC, ANNULEE, RECEPTION }

/** Un test de la liaison : [parMode] SMS numérotés pour chacun des trois transports. */
data class Mesure(
    val id: Long = 0,
    val numero: String,
    val sortant: Boolean,
    val tid: Int,
    val parMode: Int,
    val etat: EtatMesure,
    val prochain: Int = 0,
    val refus: Int = 0,
    /** Temps cumulé pour confier les SMS au réseau, en ms. */
    val dureeEnvoi: Long = 0,
    val bilan: Bilan? = null,
    val echeance: Long = 0,
    val date: Long,
) {
    val total get() = parMode * Transport.entries.size
    val active get() = etat == EtatMesure.ENVOI || etat == EtatMesure.ATTENTE || etat == EtatMesure.RECEPTION
}

data class Releve(val transport: Transport, val rang: Int, val envoi: Long, val reception: Long, val intact: Boolean)

data class BilanTransport(
    val recus: Int = 0,
    val intacts: Int = 0,
    /** Délais en secondes, d'après l'heure des deux téléphones. */
    val delaiMoyen: Int = 0,
    val delaiMax: Int = 0,
    val rafaleMax: Int = 0,
    val desordre: Int = 0,
)

data class Bilan(val parMode: Int, val lignes: List<BilanTransport>) {
    fun pertes(t: Transport) = 1.0 - lignes[t.ordinal].intacts.toDouble() / parMode

    /** Premier transport, dans l'ordre de préférence, qui livre un contenu intact avec 10 % de pertes au plus. */
    val conseille: Transport? get() = Transport.entries.firstOrNull { pertes(it) <= 0.10 + 1e-9 }

    fun octets(): ByteArray {
        val o = ArrayList<Byte>(TAILLE)
        o += parMode.toByte()
        for (l in lignes) {
            o += l.recus.toByte()
            o += l.intacts.toByte()
            for (d in listOf(l.delaiMoyen, l.delaiMax)) {
                val x = d.coerceIn(0, 65535)
                o += (x shr 8).toByte()
                o += x.toByte()
            }
            o += l.rafaleMax.toByte()
            o += l.desordre.toByte()
        }
        return o.toByteArray()
    }

    companion object {
        const val TAILLE = 1 + 3 * 8

        fun lire(o: ByteArray): Bilan? {
            if (o.size != TAILLE || o[0].toInt() <= 0) return null
            fun u(i: Int) = o[i].toInt() and 0xFF
            return Bilan(u(0), List(3) { t ->
                val b = 1 + t * 8
                BilanTransport(u(b), u(b + 1), u(b + 2) * 256 + u(b + 3), u(b + 4) * 256 + u(b + 5), u(b + 6), u(b + 7))
            })
        }

        fun calculer(parMode: Int, releves: List<Releve>) = Bilan(parMode, Transport.entries.map { t ->
            val r = releves.filter { it.transport == t }
            val intacts = r.filter { it.intact }
            val delais = intacts.map { ((it.reception - it.envoi) / 1000.0).coerceAtLeast(0.0) }
            val rangs = intacts.map { it.rang }.toSet()
            var rafale = 0
            var suite = 0
            for (i in 0 until parMode) {
                suite = if (i in rangs) 0 else suite + 1
                rafale = maxOf(rafale, suite)
            }
            val ordre = intacts.sortedBy { it.reception }.map { it.rang }
            BilanTransport(
                recus = r.size,
                intacts = intacts.size,
                delaiMoyen = if (delais.isEmpty()) 0 else Math.round(delais.average()).toInt(),
                delaiMax = Math.round(delais.maxOrNull() ?: 0.0).toInt(),
                rafaleMax = rafale,
                desordre = ordre.zipWithNext().count { (a, b) -> b < a },
            )
        })
    }
}

/** La base de données, vue par le moteur. */
interface Stockage {
    fun <T> transaction(bloc: () -> T): T

    fun contact(numero: String): Contact?
    fun contacts(): List<Contact>
    fun enregistrer(c: Contact)
    fun supprimerContact(numero: String)

    fun message(id: Long): Message?
    /** Du plus ancien au plus récent. */
    fun messages(numero: String): List<Message>
    fun ajouter(m: Message): Long
    fun modifier(m: Message)
    fun supprimerMessages(numero: String)
    fun supprimerMessage(id: Long)
    /** Efface les fichiers de la photo ou de la voix, sans toucher au message. */
    fun effacerImage(m: Message)

    fun transfert(id: Long): Transfert?
    fun transfert(numero: String, sortant: Boolean, compteur: Long): Transfert?
    fun transfertsActifs(): List<Transfert>
    fun transfertsDuMessage(idMessage: Long): List<Transfert>
    fun transfertsDuContact(numero: String): List<Transfert>
    fun ajouter(t: Transfert): Long
    fun modifier(t: Transfert)
    fun supprimerTransferts(numero: String)

    fun ajouterFragment(idTransfert: Long, idx: Int, donnees: ByteArray): Boolean
    fun fragments(idTransfert: Long): Map<Int, ByteArray>
    fun effacerFragments(idTransfert: Long)

    fun controles(): List<Controle>
    fun ajouter(c: Controle)
    fun modifier(c: Controle)
    fun supprimerControle(id: Long)

    fun mesures(): List<Mesure>
    fun ajouter(m: Mesure): Long
    fun modifier(m: Mesure)
    fun ajouterReleve(idMesure: Long, r: Releve): Boolean
    fun releves(idMesure: Long): List<Releve>

    /** Enregistre l'image ou la voix compressée et rend son nom. */
    fun ecrireImage(octets: ByteArray): String
    fun lireImage(nom: String): ByteArray?
}

/** Ce que le moteur signale à l'application. */
interface Evenements {
    fun change() {}
    /** Un contact vérifié n'a plus la même clé. */
    fun cleChangee(c: Contact) {}
    fun messageRecu(c: Contact, m: Message) {}
    /** Un message déjà confié au serveur ne doit plus partir. */
    fun relaisAnnule(id: ByteArray) {}
    /** Un message arrivé grâce au serveur est complet, ou l'accusé de l'un des nôtres est arrivé par SMS. */
    fun relaisRecu(id: ByteArray) {}
}

/** Ce que l'application sait de l'entourage. */
interface Entourage {
    /** La clé publique du serveur d'entraide, ou null s'il n'y en a pas. */
    val serveur: ByteArray?

    /** Vrai si ce numéro est dans le répertoire et que l'utilisateur ne l'a pas retiré de sa famille. */
    fun estProche(numero: String): Boolean

    /** Le serveur est joignable : un accusé peut passer par Internet au lieu de coûter un SMS. */
    val enLigne: Boolean

    /** Vrai s'il faut d'abord essayer Internet pour ce numéro. */
    fun parInternet(numero: String): Boolean
}

/** Ce qui permet de prouver au serveur ce qu'un contact a écrit. */
class Preuve(val idDepot: ByteArray, val contenu: ByteArray, val cle: ByteArray)

class SmsSortant internal constructor(
    val numero: String,
    val transport: Transport,
    val octets: ByteArray,
    internal val controle: Long? = null,
    internal val transfert: Long? = null,
    internal val mesure: Long? = null,
    /** Un SMS ordinaire : [octets] est vide. */
    val texte: String? = null,
    /** Un SMS envoyé pour quelqu'un d'autre : le numéro de la tâche. */
    val relais: Long? = null,
) {
    companion object {
        /** Un texte lisible, sans lien avec une conversation. */
        fun ordinaire(numero: String, texte: String) = SmsSortant(numero, Transport.UNICODE, ByteArray(0), texte = texte)
        fun relaye(numero: String, transport: Transport, octets: ByteArray, tache: Long) = SmsSortant(numero, transport, octets, relais = tache)
    }
}

enum class Issue { ENVOYE, PAS_DE_RESEAU, REFUSE }
