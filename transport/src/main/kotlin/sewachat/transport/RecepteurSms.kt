package sewachat.transport

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import sewachat.protocole.Transport

/** L'application reçoit ici les SMS du protocole. */
interface Destinataire {
    /** [fini] doit être appelé une fois le SMS enregistré. */
    fun smsRecu(expediteur: String, transport: Transport, octets: ByteArray, fini: () -> Unit)
    fun ordinaireRecu(expediteur: String, texte: String, fini: () -> Unit)
    /** [expediteur] : null si le MMS ne le dit pas. */
    fun mmsRecu(expediteur: String?, fini: () -> Unit)
}

class RecepteurSms : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? Destinataire ?: return
        // L'application SMS du téléphone reçoit chaque texte deux fois : la seconde annonce est pour les autres.
        if (intent.action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION && ApplicationSms.parDefaut(context)) return
        val parties = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        val expediteur = parties.firstOrNull()?.originatingAddress?.takeIf { it.isNotBlank() } ?: "Inconnu"
        val (transport, octets) = if (intent.action == Telephony.Sms.Intents.DATA_SMS_RECEIVED_ACTION) {
            val o = parties.mapNotNull { it.userData }.fold(ByteArray(0)) { a, b -> a + b }
            if (o.isEmpty()) return
            Transport.BINAIRE to o
        } else {
            val texte = parties.joinToString("") { it.messageBody.orEmpty() }
            Transport.depuisTexte(texte) ?: run {
                val attente = goAsync()
                return app.ordinaireRecu(expediteur, texte) { attente.finish() }
            }
        }
        val attente = goAsync()
        app.smsRecu(expediteur, transport, octets) { attente.finish() }
    }
}

/** Seule l'application SMS du téléphone est prévenue de l'arrivée d'un MMS. */
class RecepteurMms : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? Destinataire ?: return
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        // L'annonce contient l'expéditeur, écrit « +237…/TYPE=PLMN ».
        val annonce = String(intent.getByteArrayExtra("data") ?: ByteArray(0), Charsets.ISO_8859_1)
        val attente = goAsync()
        app.mmsRecu(Regex("([+0-9]{3,20})/TYPE=PLMN").find(annonce)?.groupValues?.get(1)) { attente.finish() }
    }
}
