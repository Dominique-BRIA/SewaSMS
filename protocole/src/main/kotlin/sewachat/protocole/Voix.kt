package sewachat.protocole

/** Ce que l'en-tête d'une voix compressée permet de savoir sans la lire (voir codec/src/main/cpp/voix/sewavoix.c). */
object Voix {
    const val BLOC_MS = 40
    const val DUREE_MAX = 60_000

    /** Durée en ms, ou null si les octets ne sont pas une voix. */
    fun duree(octets: ByteArray): Int? {
        if (octets.size < 4 || octets[0].toInt() shr 4 != 1) return null
        val blocs = ((octets[1].toInt() and 0xFF) shl 8) or (octets[2].toInt() and 0xFF)
        return (blocs * BLOC_MS).takeIf { it in 1..DUREE_MAX }
    }
}
