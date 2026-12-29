package sewachat.codec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class CodecTest {
    private val photo: Bitmap = InstrumentationRegistry.getInstrumentation().context.assets.open("perroquets.png").use { BitmapFactory.decodeStream(it) }

    private fun ecart(a: Bitmap, b: Bitmap): Double {
        val x = Bitmap.createScaledBitmap(a, 96, 64, true)
        val y = Bitmap.createScaledBitmap(b, 96, 64, true)
        var s = 0L
        for (i in 0 until 96) for (j in 0 until 64) {
            val p = x.getPixel(i, j)
            val q = y.getPixel(i, j)
            s += abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) + abs(Color.blue(p) - Color.blue(q))
        }
        return s / (96.0 * 64 * 3)
    }

    @Test fun tousLesBudgets() {
        var precedent = 100.0
        for (k in listOf(8, 16, 32, 64)) {
            val budget = 128 * k - 19
            val t = System.nanoTime()
            val o = Codec.encoder(photo, budget)!!
            val duree = (System.nanoTime() - t) / 1_000_000
            val d = Codec.decoder(o)!!
            val e = ecart(photo, d)
            Log.i("CodecTest", "K=$k octets=${o.size}/$budget ${d.width}x${d.height} écart=$e durée=${duree}ms")
            assertTrue(o.size <= budget)
            assertTrue("budget mal utilisé : ${o.size}/$budget", o.size > budget * 0.7)
            assertTrue("couleurs infidèles : $e", e < 12)
            assertTrue("la qualité doit croître", e <= precedent + 0.3)
            precedent = e
        }
    }

    @Test fun formatsInhabituels() {
        for ((l, h) in listOf(3000 to 200, 40 to 30, 513 to 771)) {
            val b = Bitmap.createBitmap(l, h, Bitmap.Config.ARGB_8888)
            for (x in 0 until l) for (y in 0 until h) b.setPixel(x, y, Color.rgb(x * 255 / l, y * 255 / h, 128))
            val d = Codec.decoder(Codec.encoder(b, 1005)!!)
            assertNotNull(d)
            assertEquals(l.toDouble() / h, d!!.width.toDouble() / d.height, 0.25 * l / h)
        }
    }

    @Test fun octetsInvalides() {
        assertNull(Codec.decoder(ByteArray(0)))
        repeat(50) { Codec.decoder(Random(it).nextBytes(500)) }
        val o = Codec.encoder(photo, 1005)!!
        repeat(50) { n -> Codec.decoder(o.copyOf().also { it[Random(n).nextInt(it.size)] = Random(n + 99).nextInt().toByte() }) }
    }
}
