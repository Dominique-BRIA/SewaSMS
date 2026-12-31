package sewachat.app

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import sewachat.liaison.Aide
import sewachat.liaison.CarteSim
import sewachat.liaison.Client
import sewachat.liaison.Hote
import sewachat.liaison.Liaison
import sewachat.liaison.Memoire
import sewachat.liaison.Refus
import sewachat.protocole.*
import sewachat.transport.EmetteurSms
import java.io.IOException

enum class EtapeVerification { AUCUNE, DEMANDE, ENVOYE }

/** [erreur] : pourquoi la dernière vérification a échoué. */
data class Verification(val etape: EtapeVerification = EtapeVerification.AUCUNE, val erreur: String? = null)

/** Un message que l'entraide n'a pas accepté. */
data class AvisEntraide(val numero: String, val texte: String)

/** L'entraide dans l'application : décide quand parler au serveur, et garde le téléphone joignable s'il aide. */
class Coordination(private val app: App, cles: Cles, private val emetteur: EmetteurSms) : Hote, Entourage, Relais {
    private val p = app.getSharedPreferences("entraide", Context.MODE_PRIVATE)
    private val memoire = object : Memoire {
        override fun lire(nom: String): String? = p.getString(nom, null)
        override fun ecrire(nom: String, valeur: String?) = p.edit().run { if (valeur == null) remove(nom) else putString(nom, valeur) }.apply()
    }
    private val client = Client({ adresse }, cles, Base64.decode(CLE_SERVEUR, Base64.DEFAULT), System::currentTimeMillis)
    val liaison = Liaison(client, cles, { app.moteur }, app.base, memoire, this, System::currentTimeMillis)

    val verification = MutableStateFlow(Verification())
    val avis = MutableStateFlow<AvisEntraide?>(null)

    /** L'application est à l'écran. */
    @Volatile var visible = false
    @Volatile private var internet = false
    @Volatile private var dernierDepot = 0L
    /** Réveillé par le serveur : l'application reste à l'écoute jusqu'à cette heure. */
    @Volatile private var eveil = 0L
    @Volatile private var connus = emptySet<String>()
    /** Remplace le répertoire du téléphone pendant les essais. */
    internal var repertoireEssai: Set<String>? = null
    private val aDire = Channel<Unit>(Channel.CONFLATED)
    private val aEcouter = Channel<Unit>(Channel.CONFLATED)
    private var attenteSms: Job? = null
    @Volatile private var arrivee = false

    // ------------------------------------------------------------------ Le fil des échanges

    fun demarrer() {
        app.portee.launch {
            relireRepertoire()
            app.base.purgerEnvois(System.currentTimeMillis() - 30 * Moteur.JOUR)
            launch { pousser() }
            launch { ecouter() }
        }
        app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                internet = true
                aPousser()
                aEcouter.trySend(Unit)
            }
            override fun onLost(n: Network) { internet = false }
        })
    }

    override fun aPousser() { aDire.trySend(Unit) }

    /** À appeler quand l'application s'ouvre ou se réveille. */
    fun reprendre() {
        aPousser()
        aEcouter.trySend(Unit)
        if (aide) runCatching { app.startForegroundService(Intent(app, ServiceEntraide::class.java)) }
        else app.stopService(Intent(app, ServiceEntraide::class.java))
        ReveilServeur.regler(app)
    }

    /** Le serveur a quelque chose pour ce téléphone. Rend la main une fois les nouvelles reçues et l'accusé rendu. */
    fun reveille() {
        if (!liaison.active) return
        eveil = System.currentTimeMillis() + Moteur.MINUTE
        try {
            liaison.ecouter(0)
            liaison.pousser()
        } catch (e: IOException) {
            Log.w("SewaSMS", "Réveil sans réponse du serveur", e)
        }
        reprendre()
    }

    private suspend fun pousser() {
        var attente = 0L
        while (true) {
            if (attente == 0L) aDire.receive() else withTimeoutOrNull(attente) { aDire.receive() }
            // Plusieurs changements se suivent souvent : une seule demande suffit.
            delay(150)
            attente = essayer(attente) {
                if (app.moteur.aConfier().isNotEmpty()) dernierDepot = System.currentTimeMillis()
                liaison.pousser()
                aEcouter.trySend(Unit)
            }
        }
    }

    private suspend fun ecouter() {
        var attente = 0L
        while (true) {
            if (!doitEcouter()) {
                aEcouter.receive()
                continue
            }
            if (attente > 0) withTimeoutOrNull(attente) { aEcouter.receive() }
            attente = essayer(attente) {
                // Une première réponse immédiate confirme que le serveur est joignable.
                liaison.ecouter(if (liaison.enLigne) 50 else 0)
            }
        }
    }

    /** Rend le temps à attendre avant un nouvel essai : 0 si tout va bien. */
    private fun essayer(precedent: Long, bloc: () -> Unit): Long = try {
        bloc()
        0
    } catch (e: IOException) {
        (precedent * 2).coerceIn(5_000, 5 * Moteur.MINUTE)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("SewaSMS", "Erreur de l'entraide", e)
        Moteur.MINUTE
    }

    private fun doitEcouter() = liaison.active && internet && (visible || aide || System.currentTimeMillis() < eveil || System.currentTimeMillis() - dernierDepot < 3 * Moteur.MINUTE)

    // ------------------------------------------------------------------ Hote et Entourage

    /** Ce téléphone envoie des SMS pour les autres. */
    val aide get() = liaison.active && liaison.aide != Aide.NON && app.parDefaut.value

    val offerts get() = liaison.compteursDuJour().relayesJour

    override val serveur: ByteArray get() = client.serveur
    override val enLigne get() = internet && liaison.enLigne
    override fun parInternet(numero: String) = enLigne && liaison.sanction?.suspend != true

    override fun contacts() = app.base.contacts()
    override fun estProche(numero: String) = numero in connus && numero !in retires

    override fun carte(): CarteSim? = if (!app.parDefaut.value) null else emetteur.carte?.let { CarteSim(it.first, it.second) }

    override fun nouvelEtat() {
        app.version.update { it + 1 }
        if (aide) app.notifications.afficherEntraide(offerts)
    }

    override fun relais() = app.pompe.relancer()

    override fun refus(numero: String, raison: String) { avis.value = AvisEntraide(numero, expliquer(raison)) }

    fun relireRepertoire() {
        val avant = connus
        connus = repertoireEssai ?: app.repertoire.tous().map { it.numero }.toSet()
        if (connus != avant) {
            app.version.update { it + 1 }
            aPousser()
        }
    }

    // ------------------------------------------------------------------ Relais

    override fun prochain(): SmsSortant? = liaison.prochainRelais()
    override fun resultat(sms: SmsSortant, issue: Issue) = liaison.resultatRelais(sms, issue)
    override fun personnels(nombre: Int) = liaison.noterPersonnel(nombre)

    fun aider(a: Aide, limite: Int) {
        liaison.aider(a, limite)
        reprendre()
    }

    // ------------------------------------------------------------------ Famille

    val retires: Set<String> get() = p.getStringSet(RETIRES, null).orEmpty()

    fun retirer(c: Contact) {
        p.edit().putStringSet(RETIRES, retires + c.numero).apply()
        c.clePublique?.let { liaison.retirer(it) }
        nouvelEtat()
    }

    fun remettre(c: Contact) {
        p.edit().putStringSet(RETIRES, retires - c.numero).apply()
        c.clePublique?.let { liaison.remettre(it) }
        nouvelEtat()
    }

    // ------------------------------------------------------------------ Vérification du numéro

    fun verifier(saisi: String) {
        if (verification.value.etape != EtapeVerification.AUCUNE) return
        verification.value = Verification(EtapeVerification.DEMANDE)
        arrivee = false
        app.portee.launch {
            val erreur = demander {
                val numero = app.repertoire.international(saisi) ?: throw Refus("NUMERO")
                val texte = liaison.demanderCode(numero)
                if (emetteur.envoyer(SmsSortant.ordinaire(numero, texte)) != Issue.ENVOYE) throw Refus("SMS")
            }
            if (erreur != null) return@launch echouer(erreur)
            // Le SMS a pu arriver avant la confirmation de son départ.
            if (arrivee) return@launch
            verification.value = Verification(EtapeVerification.ENVOYE)
            attenteSms = app.portee.launch {
                delay(3 * Moteur.MINUTE)
                echouer("Le SMS n’est pas arrivé. Vérifiez le numéro et votre réseau, puis réessayez.")
            }
        }
    }

    private fun echouer(texte: String) {
        attenteSms?.cancel()
        liaison.annulerVerification()
        verification.value = Verification(erreur = texte)
    }

    fun oublierErreur() { if (verification.value.erreur != null) verification.value = Verification() }

    /** Vrai si ce SMS est celui que ce téléphone s'est envoyé. */
    fun verificationRecue(expediteur: String, texte: String): Boolean {
        if (!liaison.estVerification(texte)) return false
        arrivee = true
        attenteSms?.cancel()
        app.portee.launch {
            val erreur = demander { liaison.verificationRecue(app.repertoire.adresse(expediteur)) }
            if (erreur != null) echouer(erreur)
            else {
                verification.value = Verification()
                reprendre()
            }
        }
        return true
    }

    fun quitter() = app.portee.launch {
        liaison.quitter()
        reprendre()
    }

    // ------------------------------------------------------------------ Demandes de l'utilisateur

    fun confier(idMessage: Long) = app.portee.launch {
        avis.value = null
        app.moteur.confier(idMessage)
    }

    /** Fait une demande au serveur. Rend null si elle a réussi, ou ce qu'il faut dire à l'utilisateur. */
    suspend fun demander(bloc: suspend () -> Unit): String? = withContext(Dispatchers.IO) {
        try {
            bloc()
            null
        } catch (e: Refus) {
            expliquer(e.raison)
        } catch (e: IOException) {
            "Internet est nécessaire. Vérifiez votre connexion, puis réessayez."
        }
    }

    private fun expliquer(raison: String) = when (raison) {
        "NUMERO" -> "Ce numéro n’est pas reconnu. L’entraide fonctionne pour l’instant avec les numéros du Cameroun."
        "NUMERO_UTILISE" -> "Ce numéro est utilisé sur un autre téléphone, ou l’était il y a quelques minutes. Réessayez dans 10 minutes."
        "TROP_DE_CODES" -> "Trop d’essais aujourd’hui. Réessayez demain."
        "AUTRE_CARTE" -> "Ce téléphone envoie ses SMS avec une autre carte SIM. Écrivez le numéro de cette carte."
        "SMS" -> "Le SMS n’est pas parti. Vérifiez votre crédit SMS et votre réseau, puis réessayez."
        "CODE_EXPIRE", "CODE_FAUX" -> "La vérification a pris trop de temps. Réessayez."
        "SANCTIONNE" -> "L’entraide est suspendue. Ouvrez Paramètres, puis Entraide."
        "PAS_PROCHE" -> "Cette personne ne vous a pas encore dans sa famille (Sewa)."
        "DEJA_SIGNALE" -> "Vous avez déjà signalé ce contact."
        "AUCUN_MESSAGE" -> "Aucun message récent de ce contact n’est passé par l’entraide : il ne peut pas être signalé."
        "DEJA_CONTESTEE" -> "Votre message a déjà été envoyé."
        else -> "L’entraide n’a pas pu traiter la demande. Réessayez plus tard."
    }

    companion object {
        /** Publique : elle sert à reconnaître le vrai serveur. */
        private const val CLE_SERVEUR = "Bk52XfdYJQIJXNf02WIM2yS6Gh518yWq3rZ82gcy7ls="
        private const val RETIRES = "hors_famille"

        /** Modifiée par les essais, qui ne doivent pas toucher au vrai serveur. */
        @Volatile var adresse = "https://sewasms.austriaeast.cloudapp.azure.com"
    }
}
