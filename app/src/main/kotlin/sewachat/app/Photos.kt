package sewachat.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import sewachat.codec.Codec
import java.io.File

class Photos(private val contexte: Context, private val base: BaseSqlite) {
    private val memoire = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(k: String, b: Bitmap) = b.byteCount
    }

    fun dejaLue(nom: String): Bitmap? = memoire[nom]

    fun lire(nom: String): Bitmap? = memoire[nom] ?: base.lireImage(nom)?.let { Codec.decoder(it) }?.also { memoire.put(nom, it) }

    /** Ouvre une photo choisie par l'utilisateur, à l'endroit et réduite. */
    fun ouvrir(uri: Uri): Bitmap? {
        val r = contexte.contentResolver
        val bornes = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bornes) }
        if (bornes.outWidth <= 0) return null
        val o = BitmapFactory.Options()
        o.inSampleSize = Integer.highestOneBit(maxOf(1, maxOf(bornes.outWidth, bornes.outHeight) / (2 * Codec.REFERENCE)))
        val b = r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val m = Matrix()
        val sens = r.openInputStream(uri)?.use { ExifInterface(it) }
        if (sens?.isFlipped == true) m.postScale(-1f, 1f)
        m.postRotate((sens?.rotationDegrees ?: 0).toFloat())
        val droite = if (m.isIdentity) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        return Codec.reduire(droite, Codec.REFERENCE)
    }

    fun garderOriginal(idMessage: Long, photo: Bitmap) =
        base.original(idMessage).outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 92, it) }

    fun original(idMessage: Long): Bitmap? = base.original(idMessage).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /** Enregistre la photo dans la galerie. */
    fun exporter(b: Bitmap): Boolean = runCatching {
        val nom = "SewaChat-${System.currentTimeMillis()}.jpg"
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, nom)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SewaChat")
            else {
                @Suppress("DEPRECATION")
                val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "SewaChat").apply { mkdirs() }
                @Suppress("DEPRECATION") put(MediaStore.Images.Media.DATA, File(d, nom).path)
            }
        }
        val r = contexte.contentResolver
        val uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
        r.openOutputStream(uri)!!.use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }.getOrDefault(false)
}
