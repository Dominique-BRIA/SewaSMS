package sewachat.app

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import sewachat.protocole.Issue
import sewachat.protocole.Moteur
import sewachat.protocole.SmsOrdinaire
import sewachat.protocole.SmsSortant
import sewachat.transport.EmetteurSms

enum class Reseau { DISPONIBLE, ABSENT, CARTE_A_CHOISIR }

/** Les SMS à envoyer pour les autres. Ils passent après ceux de l'utilisateur. */
interface Relais {
    fun prochain(): SmsSortant?
    fun resultat(sms: SmsSortant, issue: Issue)
    /** Des SMS de l'utilisateur sont partis. */
    fun personnels(nombre: Int)
}

/**
 * Envoie les SMS un par un, à la bonne cadence, et surveille les délais.
 * [occupee] reste vrai tant qu'il faut garder l'application éveillée.
 */
class Pompe(
    private val portee: CoroutineScope,
    private val moteur: Moteur,
    private val emetteur: EmetteurSms,
    private val preparer: suspend () -> Unit,
    private val reveiller: (Long) -> Unit,
    private val noterEnvoi: (String, String) -> Unit,
    private val relais: Relais,
) {
    val occupee = MutableStateFlow(false)
    val reseau = MutableStateFlow(Reseau.DISPONIBLE)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var travail: Job? = null
    private var dernier = -CADENCE
    private var absences = 0

    /** Reprend l'envoi s'il y a de quoi faire. Sans effet si la pompe tourne déjà. */
    @Synchronized
    fun relancer() {
        signal.trySend(Unit)
        if (travail?.isActive != true) {
            occupee.value = true
            travail = portee.launch { tourner() }
        }
    }

    private suspend fun tourner() {
        while (true) {
            try {
                val prochaine = moteur.echeances()
                if (moteur.nettePreparable() != null) preparer()
                val sms = moteur.prochainSms() ?: relais.prochain()
                if (sms != null) {
                    val reste = dernier + CADENCE - SystemClock.elapsedRealtime()
                    // Une réponse urgente peut arriver pendant l'attente : on choisit de nouveau.
                    if (reste > 0) {
                        attendre(reste)
                        continue
                    }
                    if (emetteur.carteAChoisir) {
                        reseau.value = Reseau.CARTE_A_CHOISIR
                        attendre(10_000)
                        continue
                    }
                    val debut = SystemClock.elapsedRealtime()
                    val issue = emetteur.envoyer(sms)
                    dernier = debut
                    if (sms.relais != null) relais.resultat(sms, issue)
                    else {
                        moteur.resultat(sms, issue, SystemClock.elapsedRealtime() - debut)
                        if (issue == Issue.ENVOYE) {
                            relais.personnels(sms.texte?.let { SmsOrdinaire.nombre(it) } ?: 1)
                            sms.texte?.let { noterEnvoi(sms.numero, it) }
                        }
                    }
                    reseau.value = if (issue == Issue.PAS_DE_RESEAU) Reseau.ABSENT else Reseau.DISPONIBLE
                    if (issue == Issue.PAS_DE_RESEAU && ++absences >= 20) {
                        // Longue coupure : on laisse le téléphone dormir et on réessaie plus tard.
                        absences = 0
                        reveiller(System.currentTimeMillis() + 10 * Moteur.MINUTE)
                        signal.tryReceive()
                        if (finir()) return
                    }
                    if (issue == Issue.ENVOYE) absences = 0
                    else attendre(if (issue == Issue.PAS_DE_RESEAU) 15_000 else 5_000)
                    continue
                }
                reseau.value = Reseau.DISPONIBLE
                val delai = prochaine?.let { it - System.currentTimeMillis() }
                if (delai != null && delai < ECOUTE) {
                    attendre(maxOf(200, delai))
                    continue
                }
                prochaine?.let(reveiller)
            } catch (e: RuntimeException) {
                Log.e("SewaSMS", "Erreur pendant l'envoi", e)
                attendre(5_000)
                continue
            }
            if (finir()) return
        }
    }

    /** S'arrête, sauf si du travail est arrivé entre-temps. */
    @Synchronized
    private fun finir(): Boolean {
        if (signal.tryReceive().isSuccess) return false
        occupee.value = false
        travail = null
        return true
    }

    private suspend fun attendre(ms: Long) { withTimeoutOrNull(ms) { signal.receive() } }

    private companion object {
        /** Sous la limite d'Android : 30 SMS par minute. */
        const val CADENCE = 2_100L
        const val ECOUTE = 3 * 60_000L
    }
}
