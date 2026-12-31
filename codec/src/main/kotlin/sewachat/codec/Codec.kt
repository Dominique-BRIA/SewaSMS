package sewachat.codec

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.roundToInt

internal object Natif {
    init { System.loadLibrary("sewacodec") }
    external fun encoder(pixels: IntArray, l: Int, h: Int, budget: Int, cotes: IntArray): ByteArray?
    external fun decoder(octets: ByteArray): IntArray?
    external fun encoderVoix(son: ShortArray, n: Int, qualite: Int, capacite: Int, surcout: Int, max: Int): ByteArray?
    external fun decoderVoix(octets: ByteArray): ShortArray?
}

object Codec {
    /** Grand côté de l'image de référence, à laquelle le résultat est comparé. */
    const val REFERENCE = 768

    /** La meilleure image qui tient dans [budget] octets. Calcul long : jamais sur le fil d'affichage. */
    fun encoder(photo: Bitmap, budget: Int): ByteArray? {
        val b = reduire(photo, REFERENCE)
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val cotes = when {
            budget < 1500 -> intArrayOf(192, 256)
            budget < 3000 -> intArrayOf(256, 320)
            budget < 6000 -> intArrayOf(384, 448)
            else -> intArrayOf(448, 576)
        }
        return Natif.encoder(px, b.width, b.height, budget, cotes)
    }

    fun decoder(octets: ByteArray): Bitmap? {
        val px = Natif.decoder(octets) ?: return null
        return Bitmap.createBitmap(px, 2, px[0], px[0], px[1], Bitmap.Config.ARGB_8888)
    }

    /** Réduit par moitiés successives, pour ne pas créer de crénelage. */
    fun reduire(b: Bitmap, cote: Int): Bitmap {
        var r = if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
        while (max(r.width, r.height) >= 2 * cote) r = Bitmap.createScaledBitmap(r, max(16, r.width / 2), max(16, r.height / 2), true)
        val f = cote.toFloat() / max(r.width, r.height)
        if (f >= 1f && r.width >= 16 && r.height >= 16) return r
        val g = minOf(f, 1f)
        return Bitmap.createScaledBitmap(r, max(16, (r.width * g).roundToInt()), max(16, (r.height * g).roundToInt()), true)
    }
}
