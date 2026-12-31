package sewachat.liaison

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import sewachat.protocole.Cles
import sewachat.protocole.LienServeur
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

class Reponse(val statut: Int, private val corps: String) {
    val ok get() = statut == 200
    val erreur: String? get() = if (ok) null else runCatching { JSONObject(corps).optString("erreur") }.getOrNull().orEmpty()
    val objet: JSONObject get() = lire() as? JSONObject ?: throw IOException("Réponse illisible")
    val liste: JSONArray get() = lire() as? JSONArray ?: throw IOException("Réponse illisible")

    private fun lire(): Any? = try {
        JSONTokener(corps).nextValue()
    } catch (e: org.json.JSONException) {
        throw IOException("Réponse illisible", e)
    }
}

/** Parle au serveur. Chaque demande est signée ; une panne ou un serveur occupé lève une [IOException]. */
class Client(private val adresse: () -> String, private val cles: Cles, val serveur: ByteArray, private val horloge: () -> Long) {
    private val lien = checkNotNull(LienServeur.duTelephone(cles, serveur)) { "Clé du serveur inutilisable" }

    /** Écart entre l'heure du serveur et celle du téléphone, souvent mal réglée. */
    @Volatile var decalage = 0L
        private set

    fun envoyer(methode: String, chemin: String, corps: Any? = null, attente: Int = 0): Reponse {
        val octets = corps?.toString()?.toByteArray() ?: ByteArray(0)
        val r = essayer(methode, chemin, octets, attente)
        return if (r.erreur == "HEURE") essayer(methode, chemin, octets, attente) else r
    }

    private fun essayer(methode: String, chemin: String, octets: ByteArray, attente: Int): Reponse {
        val date = horloge() + decalage
        val c = URL(adresse() + chemin).openConnection() as HttpURLConnection
        try {
            c.requestMethod = methode
            c.connectTimeout = 15_000
            c.readTimeout = 20_000 + attente * 1000
            c.useCaches = false
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "SewaSMS")
            c.setRequestProperty("Sewa-Cle", b64(cles.publique))
            c.setRequestProperty("Sewa-Date", date.toString())
            c.setRequestProperty("Sewa-Signature", b64(lien.signer(methode, chemin, date, octets)))
            if (octets.isNotEmpty()) {
                c.setRequestProperty("Content-Type", "application/json")
                c.doOutput = true
                c.setFixedLengthStreamingMode(octets.size)
                c.outputStream.use { it.write(octets) }
            }
            val statut = c.responseCode
            c.getHeaderField("Sewa-Date")?.toLongOrNull()?.let { decalage = it - horloge() }
            val texte = (if (statut < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes()) }.orEmpty()
            if (statut >= 500 || statut in 300..399) throw IOException("Serveur indisponible ($statut)")
            return Reponse(statut, texte)
        } finally {
            // Une demande terminée rend sa connexion : elle resservira.
            if (attente > 0) c.disconnect()
        }
    }
}

internal fun b64(o: ByteArray): String = Base64.getEncoder().encodeToString(o)
internal fun octets(s: String): ByteArray = Base64.getDecoder().decode(s)
internal fun JSONArray.objets() = List(length()) { getJSONObject(it) }
internal fun JSONObject.texteOuNul(n: String): String? = if (isNull(n)) null else getString(n)
internal fun hex(o: ByteArray) = o.joinToString("") { "%02x".format(it) }
