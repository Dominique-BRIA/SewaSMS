package sewachat.codec

/** La voix, en 16 bits et une seule voie. Calculs trop longs pour le fil d'affichage. */
object CodecVoix {
    const val FREQUENCE = 16_000

    /**
     * [qualite] : 0 (la meilleure) à 15 (la plus légère). Elle monte d'elle-même tant que le nombre de SMS de [capacite] octets,
     * dont [surcout] réservés, ne change pas, et baisse si la voix dépasse [max] octets. Rend un tableau vide si aucun son n'est audible.
     */
    fun encoder(son: ShortArray, qualite: Int, capacite: Int, surcout: Int, max: Int): ByteArray? =
        Natif.encoderVoix(son, son.size, qualite, capacite, surcout, max)

    fun decoder(octets: ByteArray): ShortArray? = Natif.decoderVoix(octets)
}
