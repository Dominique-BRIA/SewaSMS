package sewachat.protocole

/** Un SMS ordinaire, lisible sur tout téléphone. */
object SmsOrdinaire {
    private const val ALPHABET = "@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà"
    private const val DOUBLES = "^{}\\[~]|€"

    /** Nombre de SMS facturés : 160 caractères par SMS, ou 70 si un caractère comme « ê » sort de l'alphabet des SMS. */
    fun nombre(texte: String): Int {
        val simple = texte.all { it in ALPHABET || it in DOUBLES }
        val n = if (simple) texte.length + texte.count { it in DOUBLES } else texte.length
        val (seul, suite) = if (simple) 160 to 153 else 70 to 67
        return if (n <= seul) 1 else (n + suite - 1) / suite
    }
}

/** Les trois façons de remplir un SMS, dans l'ordre de préférence. [capacite] : octets utiles, sans l'en-tête. */
enum class Transport(val capacite: Int) {
    BINAIRE(128),
    UNICODE(124),
    SIMPLE(112);

    companion object {
        const val PORT: Short = 16001
        private const val PREFIXE_UNICODE = '\uA015'
        private const val PREFIXE_SIMPLE = "Sw2:"
        private const val BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        // 32 768 caractères courants, jamais modifiés par une normalisation Unicode.
        private val plages = listOf(0x3400..0x4DB5, 0x4E00..0x9FA5, 0xAC00..0xD7A3)
        private val alphabet = CharArray(32768).also { a ->
            var n = 0
            for (p in plages) for (c in p) if (n < a.size) a[n++] = c.toChar()
            check(n == a.size)
        }
        private val valeurs = HashMap<Char, Int>(65536).also { m -> alphabet.forEachIndexed { i, c -> m[c] = i } }
        private val valeurs64 = BASE64.withIndex().associate { it.value to it.index }

        fun versTexte(t: Transport, o: ByteArray): String = when (t) {
            BINAIRE -> error("Le transport binaire n'a pas de forme texte")
            UNICODE -> PREFIXE_UNICODE + coder(o, 15) { alphabet[it] }
            SIMPLE -> PREFIXE_SIMPLE + coder(o, 6) { BASE64[it] }
        }

        /** Rend le transport et les octets, ou null si ce SMS n'est pas pour SewaChat. */
        fun depuisTexte(s: String): Pair<Transport, ByteArray>? = when {
            s.startsWith(PREFIXE_UNICODE) -> decoder(s.drop(1).trimEnd(), 15) { valeurs[it] }?.let { UNICODE to it }
            s.startsWith(PREFIXE_SIMPLE) -> decoder(s.drop(PREFIXE_SIMPLE.length).trimEnd(), 6) { valeurs64[it] }?.let { SIMPLE to it }
            else -> null
        }

        private inline fun coder(o: ByteArray, bits: Int, car: (Int) -> Char): String {
            val s = StringBuilder()
            var tampon = 0
            var n = 0
            for (b in o) {
                tampon = (tampon shl 8) or (b.toInt() and 0xFF)
                n += 8
                while (n >= bits) {
                    n -= bits
                    s.append(car((tampon shr n) and ((1 shl bits) - 1)))
                }
                tampon = tampon and ((1 shl n) - 1)
            }
            if (n > 0) s.append(car((tampon shl (bits - n)) and ((1 shl bits) - 1)))
            return s.toString()
        }

        private inline fun decoder(s: String, bits: Int, valeur: (Char) -> Int?): ByteArray? {
            val o = ByteArray(s.length * bits / 8)
            var tampon = 0
            var n = 0
            var i = 0
            for (c in s) {
                tampon = (tampon shl bits) or (valeur(c) ?: return null)
                n += bits
                while (n >= 8) {
                    n -= 8
                    o[i++] = (tampon shr n).toByte()
                }
                tampon = tampon and ((1 shl n) - 1)
            }
            return o
        }
    }
}
