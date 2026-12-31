package sewachat.app

import android.Manifest
import android.app.Service
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.provider.Telephony.Sms
import android.util.Log
import sewachat.protocole.EtatMessage
import sewachat.protocole.Genre
import sewachat.protocole.Message
import sewachat.protocole.Moteur
import sewachat.protocole.Transport
import sewachat.transport.ApplicationSms
import kotlin.math.abs

/**
 * Le registre des SMS, commun à toutes les applications du téléphone. L'application SMS par défaut le tient à jour :
 * si l'utilisateur en change un jour, il y retrouve ses SMS. Les SMS du protocole n'y entrent pas, ils y seraient illisibles.
 */
class SmsDuTelephone(private val contexte: Context, private val repertoire: Repertoire) {
    val parDefaut get() = ApplicationSms.parDefaut(contexte)
    val lisible get() = contexte.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun noterReception(expediteur: String, texte: String) = noter(Sms.Inbox.CONTENT_URI, expediteur, texte)
    fun noterEnvoi(numero: String, texte: String) = noter(Sms.Sent.CONTENT_URI, numero, texte)

    private fun noter(ou: Uri, adresse: String, texte: String) = proteger(Unit) {
        contexte.contentResolver.insert(ou, ContentValues().apply {
            put(Sms.ADDRESS, adresse)
            put(Sms.BODY, texte)
            put(Sms.DATE, System.currentTimeMillis())
            put(Sms.READ, 1)
            put(Sms.SEEN, 1)
        })
    }

    /** Les SMS reçus et envoyés, du plus récent au plus ancien. Null si le registre ne répond pas : à retenter plus tard. */
    fun lire(nombre: Int): List<Message>? = proteger(null) {
        val r = ArrayList<Message>()
        val adresses = HashMap<String, String>()
        contexte.contentResolver.query(
            Sms.CONTENT_URI, arrayOf(Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.TYPE, Sms.READ), "${Sms.TYPE} IN (${Sms.MESSAGE_TYPE_INBOX}, ${Sms.MESSAGE_TYPE_SENT})", null, "${Sms.DATE} DESC",
        )?.use { c ->
            while (r.size < nombre && c.moveToNext()) {
                val adresse = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val texte = c.getString(1)?.takeIf { it.isNotBlank() && Transport.depuisTexte(it) == null } ?: continue
                val recu = c.getInt(3) == Sms.MESSAGE_TYPE_INBOX
                r += Message(
                    numero = adresses.getOrPut(adresse) { repertoire.adresse(adresse) }, recu = recu, genre = Genre.TEXTE, texte = texte,
                    etat = if (recu) EtatMessage.ARRIVE else EtatMessage.ENVOYE, date = c.getLong(2), lu = !recu || c.getInt(4) != 0, clair = true,
                )
            }
        }
        r
    }

    fun effacerConversation(numero: String) = effacer(numero) { _, _, _ -> true }

    /** Au plus un SMS, le plus proche en date. */
    fun effacer(m: Message) {
        if (m.genre != Genre.TEXTE) return
        val type = if (m.recu) Sms.MESSAGE_TYPE_INBOX else Sms.MESSAGE_TYPE_SENT
        effacer(m.numero, m.date) { texte, t, date -> t == type && texte == m.texte && abs(date - m.date) < 10 * Moteur.MINUTE }
    }

    /** L'adresse d'un SMS s'écrit de plusieurs façons : on compare après l'avoir ramenée à la nôtre. */
    private fun effacer(numero: String, proche: Long? = null, choisir: (String?, Int, Long) -> Boolean) = proteger(Unit) {
        val adresses = HashMap<String, Boolean>()
        val ids = ArrayList<Pair<Long, Long>>()
        contexte.contentResolver.query(Sms.CONTENT_URI, arrayOf(Sms._ID, Sms.ADDRESS, Sms.BODY, Sms.TYPE, Sms.DATE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val adresse = c.getString(1) ?: continue
                if (adresses.getOrPut(adresse) { repertoire.adresse(adresse) == numero } && choisir(c.getString(2), c.getInt(3), c.getLong(4)))
                    ids += c.getLong(0) to c.getLong(4)
            }
        }
        val cibles = if (proche == null) ids else listOfNotNull(ids.minByOrNull { abs(it.second - proche) })
        for ((id, _) in cibles) contexte.contentResolver.delete(ContentUris.withAppendedId(Sms.CONTENT_URI, id), null, null)
    }

    /** Sans effet quand une autre application tient le registre. Une erreur ici ne doit pas faire perdre un message. */
    private fun <T> proteger(sinon: T, bloc: () -> T): T {
        if (!parDefaut || !lisible) return sinon
        return try {
            bloc()
        } catch (e: RuntimeException) {
            Log.w("SewaSMS", "Registre des SMS inaccessible", e)
            sinon
        }
    }
}

/** « smsto:+237699000001?body=Bonjour » : le premier destinataire et le texte. */
class LienSms private constructor(val adresse: String, val texte: String) {
    companion object {
        private val schemas = setOf("sms", "smsto", "mms", "mmsto")

        fun lire(i: Intent?): LienSms? {
            val uri = i?.data?.takeIf { it.scheme?.lowercase() in schemas } ?: return null
            val brut = uri.encodedSchemeSpecificPart.orEmpty()
            val adresse = Uri.decode(brut.substringBefore('?')).removePrefix("//").split(',', ';').first().trim()
            val corps = brut.substringAfter('?', "").split('&').firstOrNull { it.startsWith("body=") }?.let { Uri.decode(it.removePrefix("body=")) }
            return LienSms(adresse, i.getStringExtra("sms_body") ?: i.getStringExtra(Intent.EXTRA_TEXT) ?: corps ?: "")
        }
    }
}

/** « Répondre par SMS » depuis un appel entrant. Le texte a été choisi sur l'écran d'appel. */
class ReponseRapide : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, drapeaux: Int, id: Int): Int {
        val lien = LienSms.lire(i)
        if (lien == null || lien.adresse.isEmpty() || lien.texte.isBlank()) {
            stopSelf(id)
            return START_NOT_STICKY
        }
        app.agir {
            val numero = repertoire.adresse(lien.adresse)
            moteur.ouvrir(numero, repertoire.nomOuNumero(numero))
            moteur.envoyerTexte(numero, lien.texte.trim())
            stopSelf(id)
        }
        return START_NOT_STICKY
    }
}
