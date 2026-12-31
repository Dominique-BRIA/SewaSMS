package sewachat.transport

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import sewachat.protocole.Issue
import sewachat.protocole.SmsSortant
import sewachat.protocole.Transport
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Confie les SMS au téléphone, un par un, et attend sa réponse. */
class EmetteurSms(private val contexte: Context) {
    private val attentes = ConcurrentHashMap<Int, CompletableDeferred<Int>>()
    private val suite = AtomicInteger((System.currentTimeMillis() and 0xFFFFFF).toInt())

    init {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                attentes.remove(i.getIntExtra(NUMERO, 0))?.complete(resultCode)
            }
        }
        if (Build.VERSION.SDK_INT >= 33) contexte.registerReceiver(r, IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") contexte.registerReceiver(r, IntentFilter(ACTION))
    }

    val modeAvion get() = Settings.Global.getInt(contexte.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0

    /** Téléphone à deux cartes, sans carte choisie pour les SMS. */
    val carteAChoisir: Boolean
        get() {
            val t = contexte.getSystemService(TelephonyManager::class.java)
            @Suppress("DEPRECATION") val nb = if (Build.VERSION.SDK_INT >= 30) t.activeModemCount else t.phoneCount
            return nb > 1 && !SubscriptionManager.isValidSubscriptionId(SubscriptionManager.getDefaultSmsSubscriptionId()) &&
                t.simState == TelephonyManager.SIM_STATE_READY
        }

    /** La carte qui envoie les SMS : son numéro interne, et le code de son opérateur. Null si elle n'est pas prête. */
    val carte: Pair<String, String>?
        get() {
            val id = SubscriptionManager.getDefaultSmsSubscriptionId()
            val valide = SubscriptionManager.isValidSubscriptionId(id)
            val t = contexte.getSystemService(TelephonyManager::class.java).let { if (valide) it.createForSubscriptionId(id) else it }
            if (carteAChoisir || t.simState != TelephonyManager.SIM_STATE_READY) return null
            return t.simOperator?.takeIf { it.length in 5..6 }?.let { (if (valide) id.toString() else "seule") to it }
        }

    suspend fun envoyer(sms: SmsSortant): Issue {
        if (modeAvion) return Issue.PAS_DE_RESEAU
        sms.texte?.let { return envoyerOrdinaire(sms, it) }
        val n = suite.incrementAndGet()
        val attente = CompletableDeferred<Int>()
        attentes[n] = attente
        val retour = PendingIntent.getBroadcast(
            contexte, n, Intent(ACTION).setPackage(contexte.packageName).putExtra(NUMERO, n),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            val m = gestionnaire()
            if (sms.transport == Transport.BINAIRE) m.sendDataMessage(sms.numero, null, Transport.PORT, sms.octets, retour, null)
            else m.sendTextMessage(sms.numero, null, Transport.versTexte(sms.transport, sms.octets), retour, null)
        } catch (e: RuntimeException) {
            Log.w("SewaSMS", "Envoi impossible", e)
            attentes.remove(n)
            return if (e is SecurityException) Issue.PAS_DE_RESEAU else Issue.REFUSE
        }
        val code = withTimeoutOrNull(90_000) { attente.await() }
        attentes.remove(n)
        return issue(code).also { if (it == Issue.ENVOYE) temoin?.invoke(sms) }
    }

    /** Un texte lisible par tous, en plusieurs parties s'il est long. */
    private suspend fun envoyerOrdinaire(sms: SmsSortant, texte: String): Issue {
        val m = gestionnaire()
        val parties = m.divideMessage(texte)
        val attendus = parties.map { suite.incrementAndGet() to CompletableDeferred<Int>() }
        attendus.forEach { (n, a) -> attentes[n] = a }
        val retours = attendus.map { (n, _) ->
            PendingIntent.getBroadcast(contexte, n, Intent(ACTION).setPackage(contexte.packageName).putExtra(NUMERO, n), PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        }
        try {
            m.sendMultipartTextMessage(sms.numero, null, parties, ArrayList(retours), null)
            val codes = withTimeoutOrNull(90_000L + 10_000L * parties.size) { attendus.map { it.second.await() } }
            // Sans réponse du téléphone, on ne sait pas si le SMS est parti : l'utilisateur décide de le renvoyer.
            val issues = codes?.map { issue(it) } ?: return Issue.REFUSE
            return when {
                issues.all { it == Issue.ENVOYE } -> Issue.ENVOYE.also { temoin?.invoke(sms) }
                issues.all { it == Issue.PAS_DE_RESEAU } -> Issue.PAS_DE_RESEAU
                else -> Issue.REFUSE
            }
        } catch (e: RuntimeException) {
            Log.w("SewaSMS", "Envoi impossible", e)
            return if (e is SecurityException) Issue.PAS_DE_RESEAU else Issue.REFUSE
        } finally {
            attendus.forEach { attentes.remove(it.first) }
        }
    }

    private fun issue(code: Int?) = when (code) {
        Activity.RESULT_OK -> Issue.ENVOYE
        null, SmsManager.RESULT_ERROR_NO_SERVICE, SmsManager.RESULT_ERROR_RADIO_OFF, SmsManager.RESULT_RADIO_NOT_AVAILABLE,
            SmsManager.RESULT_RIL_RADIO_NOT_AVAILABLE, SmsManager.RESULT_RIL_NETWORK_NOT_READY -> Issue.PAS_DE_RESEAU
        else -> Issue.REFUSE.also { Log.w("SewaSMS", "SMS refusé, code $code") }
    }

    private fun gestionnaire(): SmsManager {
        val id = SubscriptionManager.getDefaultSmsSubscriptionId()
        val valide = SubscriptionManager.isValidSubscriptionId(id)
        if (Build.VERSION.SDK_INT >= 31) {
            val m = contexte.getSystemService(SmsManager::class.java)
            return if (valide) m.createForSubscriptionId(id) else m
        }
        @Suppress("DEPRECATION")
        return if (valide) SmsManager.getSmsManagerForSubscriptionId(id) else SmsManager.getDefault()
    }

    companion object {
        /** Pour les essais : les émulateurs ne se transmettent pas leurs SMS, un script les relaie. */
        @Volatile var temoin: ((SmsSortant) -> Unit)? = null
        private const val ACTION = "sewachat.SMS_CONFIE"
        private const val NUMERO = "n"
    }
}
