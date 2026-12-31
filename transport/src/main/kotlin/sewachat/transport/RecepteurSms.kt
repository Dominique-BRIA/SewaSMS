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
}

class RecepteurSms : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? Destinataire ?: return
        val parties = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        val expediteur = parties.firstOrNull()?.originatingAddress ?: return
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
