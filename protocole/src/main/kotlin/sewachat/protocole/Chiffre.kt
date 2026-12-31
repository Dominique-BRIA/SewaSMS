package sewachat.protocole

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom

/** La paire de clés de ce téléphone. */
class Cles(val privee: ByteArray) {
    val publique: ByteArray = X25519PrivateKeyParameters(privee, 0).generatePublicKey().encoded

    companion object {
        fun nouvelles() = Cles(X25519PrivateKeyParameters(SecureRandom()).encoded)
    }
}

/** Les clés partagées avec un contact, une par sens et par usage. */
class Lien private constructor(
    private val envoi: ByteArray,
    private val reception: ByteArray,
    private val controleEnvoi: ByteArray,
    private val controleReception: ByteArray,
) {
    fun sceller(type: TypeTrame, compteur: Long, k: Int, clair: ByteArray) = chacha(true, envoi, type, compteur, k, clair)!!

    fun ouvrir(type: TypeTrame, compteur: Long, k: Int, scelle: ByteArray) = chacha(false, reception, type, compteur, k, scelle)

    fun signer(type: TypeTrame, compteur: Long, idx: Int, k: Int, donnees: ByteArray) =
        donnees + code(controleEnvoi, type, compteur, idx, k, donnees)

    /** Rend les données sans leur code d'authentification, ou null si le code est faux. */
    fun verifier(type: TypeTrame, compteur: Long, idx: Int, k: Int, signees: ByteArray): ByteArray? {
        if (signees.size < TAILLE_CODE) return null
        val d = signees.copyOf(signees.size - TAILLE_CODE)
        val attendu = code(controleReception, type, compteur, idx, k, d)
        return if (MessageDigest.isEqual(attendu, signees.copyOfRange(d.size, signees.size))) d else null
    }

    private fun chacha(chiffrer: Boolean, cle: ByteArray, type: TypeTrame, compteur: Long, k: Int, entree: ByteArray): ByteArray? {
        val c = quatre(compteur)
        val a = ChaCha20Poly1305()
        a.init(chiffrer, AEADParameters(KeyParameter(cle), 128, ByteArray(8) + c, byteArrayOf(type.code.toByte()) + c + k.toByte()))
        val s = ByteArray(a.getOutputSize(entree.size))
        return try {
            val n = a.processBytes(entree, 0, entree.size, s, 0)
            a.doFinal(s, n)
            s
        } catch (e: InvalidCipherTextException) {
            null
        }
    }

    private fun code(cle: ByteArray, type: TypeTrame, compteur: Long, idx: Int, k: Int, d: ByteArray): ByteArray {
        val m = HMac(SHA256Digest())
        m.init(KeyParameter(cle))
        val entete = byteArrayOf(type.code.toByte()) + quatre(compteur) + idx.toByte() + k.toByte()
        m.update(entete, 0, entete.size)
        m.update(d, 0, d.size)
        return ByteArray(m.macSize).also { m.doFinal(it, 0) }.copyOf(TAILLE_CODE)
    }

    companion object {
        /** Clé connue de tous : le contenu n'est pas secret, seulement contrôlé contre les erreurs. */
        val ouvert = "SewaChat 2 contenu non chiffre   ".toByteArray().copyOf(32).let { Lien(it, it, it, it) }

        /** Null si la clé reçue n'est pas utilisable. */
        fun etablir(moi: Cles, autre: ByteArray): Lien? {
            val secret = ByteArray(32)
            try {
                val x = X25519Agreement()
                x.init(X25519PrivateKeyParameters(moi.privee, 0))
                x.calculateAgreement(X25519PublicKeyParameters(autre, 0), secret, 0)
            } catch (e: RuntimeException) {
                return null
            }
            fun cle(usage: String, de: ByteArray, vers: ByteArray): ByteArray {
                val h = HKDFBytesGenerator(SHA256Digest())
                h.init(HKDFParameters(secret, null, "SewaChat 2 $usage".toByteArray() + de + vers))
                return ByteArray(32).also { h.generateBytes(it, 0, 32) }
            }
            return Lien(
                cle("contenu", moi.publique, autre), cle("contenu", autre, moi.publique),
                cle("controle", moi.publique, autre), cle("controle", autre, moi.publique),
            )
        }
    }
}

/** Le code de 24 chiffres à comparer de vive voix (section 4.7 du dossier). */
object CodeVerification {
    private const val MODULO = 1_000_000_000_000L
    private const val ITERATIONS = 1_000_000

    /** Les 12 chiffres d'une clé. Calcul volontairement lent : à faire une seule fois par clé. */
    fun moitie(cle: ByteArray, iterations: Int = ITERATIONS): String {
        val g = PKCS5S2ParametersGenerator(SHA256Digest())
        g.init(cle, "SewaChat verification 1".toByteArray(), iterations)
        val h = (g.generateDerivedParameters(256) as KeyParameter).key
        var n = 0L
        for (i in 0 until 8) n = (n shl 8) or (h[i].toLong() and 0xFF)
        return java.lang.Long.remainderUnsigned(n, MODULO).toString().padStart(12, '0')
    }

    /** Six groupes de quatre chiffres, identiques sur les deux téléphones. */
    fun code(a: String, b: String): List<String> = listOf(a, b).sorted().joinToString("").chunked(4)
}

internal fun quatre(n: Long) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
internal fun lireQuatre(o: ByteArray, i: Int): Long =
    (0 until 4).fold(0L) { n, j -> (n shl 8) or (o[i + j].toLong() and 0xFF) }
