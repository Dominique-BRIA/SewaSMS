package sewachat.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import sewachat.codec.Codec
import sewachat.protocole.Cles
import sewachat.protocole.CodeVerification
import sewachat.protocole.Mode
import sewachat.protocole.Transport
import kotlin.random.Random

/** Durées mesurées sur ce téléphone, en millisecondes. */
data class Vitesse(val date: Long, val photos: List<Long>, val code: Long) {
    fun texte() = (listOf(date) + photos + code).joinToString(";")

    companion object {
        fun lire(s: String?): Vitesse? {
            val n = s?.split(';')?.mapNotNull { it.toLongOrNull() } ?: return null
            return if (n.size == Mode.entries.size + 2) Vitesse(n.first(), n.subList(1, n.size - 1), n.last()) else null
        }

        /** [etape] reçoit le numéro de l'épreuve en cours, à partir de 0. */
        fun mesurer(etape: (Int) -> Unit): Vitesse {
            val photo = scene()
            val photos = Mode.entries.mapIndexed { i, m ->
                etape(i)
                chrono { checkNotNull(Codec.encoder(photo, Transport.BINAIRE.capacite * m.k - 19)) }
            }
            etape(Mode.entries.size)
            val cle = Cles.nouvelles().publique
            return Vitesse(System.currentTimeMillis(), photos, chrono { CodeVerification.moitie(cle) })
        }

        private inline fun chrono(f: () -> Unit): Long {
            val t = System.nanoTime()
            f()
            return (System.nanoTime() - t) / 1_000_000
        }

        /** Une image de synthèse aussi riche qu'une photo : dégradé, formes et grain, toujours identique. */
        private fun scene(): Bitmap {
            val b = Bitmap.createBitmap(1536, 1024, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(0f, 0f, 0f, 1024f, Color.rgb(120, 150, 190), Color.rgb(70, 90, 60), Shader.TileMode.CLAMP)
            c.drawPaint(p)
            p.shader = null
            val h = Random(7)
            repeat(400) {
                p.color = Color.rgb(h.nextInt(256), h.nextInt(256), h.nextInt(256))
                p.alpha = 60 + h.nextInt(140)
                val x = h.nextInt(1536).toFloat()
                val y = h.nextInt(1024).toFloat()
                val r = 6f + h.nextInt(90)
                if (it % 2 == 0) c.drawCircle(x, y, r, p) else c.drawRect(x, y, x + r * 2, y + r, p)
            }
            return b
        }
    }
}
