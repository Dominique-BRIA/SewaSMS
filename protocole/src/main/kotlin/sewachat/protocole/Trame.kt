package sewachat.protocole

enum class TypeTrame(val code: Int, val tailleFixe: Int?) {
    TXT(1, null),
    IMG(2, null),
    GET(3, 1 + TAILLE_CODE),
    REQ(4, 1 + TAILLE_CODE),
    ACK(5, 2 + TAILLE_CODE),
    KEY(6, 36),
    END(7, TAILLE_CODE),
    TEST(8, null),
    BILAN(9, Bilan.TAILLE + TAILLE_CODE),

    /** Une photo non chiffrée, pour un téléphone dont on n'a pas encore la clé. */
    IMG_CLAIR(10, null),

    /** Un message vocal. La version 1.2 ne connaît pas ces deux types et les ignore. */
    VOIX(11, null),
    VOIX_CLAIR(12, null),

    /** Un SMS envoyé par le téléphone d'un proche ou d'un volontaire. Les versions 1 ignorent ce type et le suivant. */
    RELAIS(13, null),

    /** « Vous êtes un proche » : à présenter au serveur. */
    ATTESTATION(14, LienServeur.TAILLE_ATTESTATION + TAILLE_CODE);

    val clair get() = this == IMG_CLAIR || this == VOIX_CLAIR
    val vocal get() = this == VOIX || this == VOIX_CLAIR

    companion object {
        fun de(code: Int) = entries.firstOrNull { it.code == code }
    }
}

const val VERSION = 2
const val TAILLE_ENTETE = 5
const val TAILLE_CODE = 16

/** Un SMS du protocole : en-tête de 5 octets, puis les données. */
class Trame(
    val type: TypeTrame,
    val tid: Int,
    val idx: Int,
    val k: Int,
    val donnees: ByteArray,
    /** Octets ajoutés après les données d'un type de taille fixe. Les versions 1 les ignorent. */
    val ajout: ByteArray = ByteArray(0),
) {

    fun octets(): ByteArray {
        val o = ByteArray(TAILLE_ENTETE + donnees.size + ajout.size)
        o[0] = ((VERSION shl 5) or type.code).toByte()
        o[1] = (tid shr 8).toByte()
        o[2] = tid.toByte()
        o[3] = idx.toByte()
        o[4] = k.toByte()
        donnees.copyInto(o, TAILLE_ENTETE)
        ajout.copyInto(o, TAILLE_ENTETE + donnees.size)
        return o
    }

    companion object {
        fun lire(o: ByteArray): Trame? {
            if (o.size <= TAILLE_ENTETE) return null
            val vt = o[0].toInt() and 0xFF
            if (vt shr 5 != VERSION) return null
            val type = TypeTrame.de(vt and 0x1F) ?: return null
            var fin = o.size
            // Un transport texte peut ajouter un octet nul de bourrage.
            type.tailleFixe?.let {
                fin = TAILLE_ENTETE + it
                if (o.size < fin) return null
            }
            return Trame(
                type,
                ((o[1].toInt() and 0xFF) shl 8) or (o[2].toInt() and 0xFF),
                o[3].toInt() and 0xFF,
                o[4].toInt() and 0xFF,
                o.copyOfRange(TAILLE_ENTETE, fin),
                o.copyOfRange(fin, o.size),
            )
        }
    }
}
