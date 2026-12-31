package sewachat.codec

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class CodecVoixTest {
    private fun encoder(son: ShortArray, q: Int, max: Int = 8173) = CodecVoix.encoder(son, q, 128, 19, max)!!

    @Test fun toutesLesQualites() {
        val son = voixDEssai(10)
        for (q in listOf(0, 4, 9, 15)) {
            val t = System.nanoTime()
            val o = encoder(son, q)
            val d = System.nanoTime()
            val r = CodecVoix.decoder(o)!!
            Log.i("CodecTest", "voix q=$q : ${o.size} octets, ${(d - t) / 1_000_000} ms, lecture ${(System.nanoTime() - d) / 1_000_000} ms")
            assertTrue("durée ${r.size}", r.size in 9 * 16_000..10 * 16_000 + 1280)
            assertTrue("le son rendu s'entend", r.maxOf { it.toInt() } > 2000)
        }
        assertTrue(encoder(son, 15).size < encoder(son, 0).size)
    }

    @Test fun uneMinuteTientDansUnMessage() {
        val o = encoder(voixDEssai(60), 0, 7149)
        assertTrue(o.size <= 7149)
        assertTrue(CodecVoix.decoder(o)!!.size > 58 * 16_000)
    }

    @Test fun silence() = assertEquals(0, encoder(ShortArray(16_000), 4).size)

    @Test fun octetsAbimes() {
        val bons = encoder(voixDEssai(3), 4)
        val hasard = Random(2)
        for (i in 0 until 60) CodecVoix.decoder(bons.copyOf().also { it[hasard.nextInt(it.size)] = hasard.nextInt().toByte() })
        assertNull(CodecVoix.decoder(ByteArray(0)))
        assertNull(CodecVoix.decoder(ByteArray(200)))
        assertArrayEquals("la même voix à chaque lecture", CodecVoix.decoder(bons), CodecVoix.decoder(bons))
    }
}
