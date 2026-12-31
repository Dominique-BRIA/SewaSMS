package sewachat.protocole

import java.security.MessageDigest

/** Une clé partagée entre un téléphone et le serveur : elle prouve au serveur qui parle, sans mot de passe. */
class LienServeur private constructor(private val attestation: ByteArray, private val demande: ByteArray) {

    /** « Cette personne est un proche. » 4 octets de date, puis la preuve. */
    fun attester(proche: ByteArray, date: Long): ByteArray {
        val d = quatre(date / 1000)
        return d + hmac(attestation, proche + d).copyOf(TAILLE_CODE)
    }

    /** La date de l'attestation, en ms, ou null si elle est fausse. */
    fun verifierAttestation(proche: ByteArray, recue: ByteArray): Long? {
        if (recue.size != TAILLE_ATTESTATION) return null
        val d = recue.copyOf(4)
        val juste = MessageDigest.isEqual(hmac(attestation, proche + d).copyOf(TAILLE_CODE), recue.copyOfRange(4, recue.size))
        return if (juste) lireQuatre(d, 0) * 1000 else null
    }

    fun signer(methode: String, chemin: String, date: Long, corps: ByteArray): ByteArray =
        hmac(demande, "$methode\n$chemin\n$date\n".toByteArray() + MessageDigest.getInstance("SHA-256").digest(corps))

    fun verifier(methode: String, chemin: String, date: Long, corps: ByteArray, signature: ByteArray) =
        MessageDigest.isEqual(signer(methode, chemin, date, corps), signature)

    companion object {
        const val TAILLE_ATTESTATION = 4 + TAILLE_CODE

        /** Côté téléphone. Null si la clé du serveur n'est pas utilisable. */
        fun duTelephone(moi: Cles, serveur: ByteArray) = creer(moi, serveur, moi.publique, serveur)

        /** Côté serveur. Null si la clé du téléphone n'est pas utilisable. */
        fun duServeur(serveur: Cles, telephone: ByteArray) = creer(serveur, telephone, telephone, serveur.publique)

        private fun creer(moi: Cles, autre: ByteArray, telephone: ByteArray, serveur: ByteArray): LienServeur? {
            val secret = secretCommun(moi, autre) ?: return null
            fun cle(usage: String) = deriver(secret, "SewaSMS serveur 1 $usage".toByteArray() + telephone + serveur)
            return LienServeur(cle("attestation"), cle("demande"))
        }
    }
}

/** Le numéro du destinataire, lisible par un seul relais et pour un seul message. */
object Enveloppe {
    private const val LONGUEUR = 16

    fun fermer(relais: ByteArray, idMessage: ByteArray, numero: String): ByteArray? {
        val n = numero.toByteArray()
        if (n.size > LONGUEUR) return null
        val unique = Cles.nouvelles()
        val cle = cle(unique, relais, unique.publique, relais) ?: return null
        return unique.publique + chacha(true, cle, ByteArray(12), idMessage, n.copyOf(LONGUEUR))!!
    }

    fun ouvrir(moi: Cles, idMessage: ByteArray, enveloppe: ByteArray): String? {
        if (enveloppe.size != 32 + LONGUEUR + TAILLE_CODE) return null
        val unique = enveloppe.copyOf(32)
        val cle = cle(moi, unique, unique, moi.publique) ?: return null
        val n = chacha(false, cle, ByteArray(12), idMessage, enveloppe.copyOfRange(32, enveloppe.size)) ?: return null
        return String(n).trimEnd('\u0000')
    }

    // La clé ne sert qu'une fois : un compteur fixe suffit.
    private fun cle(moi: Cles, autre: ByteArray, unique: ByteArray, relais: ByteArray) =
        secretCommun(moi, autre)?.let { deriver(it, "SewaSMS enveloppe 1".toByteArray() + unique + relais) }
}
