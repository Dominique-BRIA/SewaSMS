package sewachat.liaison

enum class EtatTache { A_ENVOYER, ENVOYEE, REFUSEE }

/** Un SMS à envoyer pour quelqu'un d'autre. Il est effacé, numéro compris, dès que le serveur connaît le résultat. */
data class TacheRelais(
    /** Donné par le serveur. */
    val id: Long,
    val sim: String,
    val numero: String,
    val sms: ByteArray,
    /** À l'heure du téléphone, en ms. */
    val limite: Long,
    val etat: EtatTache = EtatTache.A_ENVOYER,
)

/** Un SMS parti de ce téléphone. [aide] ne permet pas de retrouver le numéro ; elle est vide pour un SMS personnel. */
class Envoi(val date: Long, val sim: String, val aide: String?)

/** Ce que le téléphone retient de l'aide donnée, pour tenir ses limites même après un redémarrage. */
interface Registre {
    /** Dans l'ordre où elles sont arrivées. */
    fun taches(): List<TacheRelais>
    fun ajouter(t: TacheRelais)
    fun modifier(t: TacheRelais)
    fun supprimerTaches(ids: List<Long>)

    fun noter(e: Envoi)
    fun envois(depuis: Long): List<Envoi>
}

/** De petites valeurs gardées entre deux démarrages. */
interface Memoire {
    fun lire(nom: String): String?
    fun ecrire(nom: String, valeur: String?)
}
