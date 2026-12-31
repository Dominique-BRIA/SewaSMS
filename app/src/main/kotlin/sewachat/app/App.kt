package sewachat.app

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sewachat.app.ui.Navigation
import sewachat.codec.Codec
import sewachat.protocole.CodeVerification
import sewachat.protocole.Contact
import sewachat.protocole.Evenements
import sewachat.protocole.Message
import sewachat.protocole.Mode
import sewachat.protocole.Moteur
import sewachat.protocole.Transport
import sewachat.transport.Destinataire
import sewachat.transport.EmetteurSms

class App : Application(), Destinataire, Evenements {
    val portee = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Change à chaque modification de la base : les écrans relisent alors leurs données. */
    val version = MutableStateFlow(0L)
    val navigation = Navigation()

    lateinit var base: BaseSqlite private set
    lateinit var reglages: Reglages private set
    lateinit var repertoire: Repertoire private set
    lateinit var photos: Photos private set
    lateinit var smsDuTelephone: SmsDuTelephone private set
    lateinit var vocaux: Vocaux private set
    lateinit var enregistreur: Enregistreur private set
    lateinit var lecteur: Lecteur private set
    lateinit var dictee: Dictee private set
    lateinit var moteur: Moteur private set
    lateinit var pompe: Pompe private set
    lateinit var notifications: Notifications private set
    lateinit var entraide: Coordination private set
    private lateinit var maCle: ByteArray
    private val calcul = Mutex()
    private val reprise = Mutex()

    /** SewaSMS est l'application SMS du téléphone. */
    val parDefaut = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        base = BaseSqlite(this)
        reglages = Reglages(this)
        repertoire = Repertoire(this)
        smsDuTelephone = SmsDuTelephone(this, repertoire)
        photos = Photos(this, base)
        vocaux = Vocaux(base)
        enregistreur = Enregistreur(this)
        lecteur = Lecteur(this, portee)
        dictee = Dictee(this)
        notifications = Notifications(this)
        val cles = reglages.cles()
        maCle = cles.publique
        val emetteur = EmetteurSms(this)
        entraide = Coordination(this, cles, emetteur)
        moteur = Moteur(base, cles, System::currentTimeMillis, this, entraide)
        pompe = Pompe(portee, moteur, emetteur, ::preparerNette, ::programmerReveil, smsDuTelephone::noterEnvoi, entraide)
        val verrou = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sewachat:envoi")
        verrou.setReferenceCounted(false)
        portee.launch {
            pompe.occupee.collect { occupee ->
                if (occupee) {
                    verrou.acquire(20 * Moteur.MINUTE)
                    garderEveillee()
                } else verrou.release()
            }
        }
        portee.launch { base.purgerOriginaux(System.currentTimeMillis() - 7 * Moteur.JOUR) }
        entraide.demarrer()
        synchroniser()
        if (smsAutorises) pompe.relancer()
    }

    /** Suit le choix de l'application SMS du téléphone, reprend les SMS déjà présents et les noms ajoutés au répertoire. */
    fun synchroniser() {
        parDefaut.value = smsDuTelephone.parDefaut
        entraide.reprendre()
        portee.launch {
            entraide.relireRepertoire()
            reprise.withLock {
                if (!parDefaut.value) reglages.smsRepris = false
                else if (!reglages.smsRepris) smsDuTelephone.lire(3000)?.let { anciens ->
                    val noms = anciens.map { it.numero }.distinct().associateWith { repertoire.nomOuNumero(it) }
                    moteur.importer(anciens) { noms.getValue(it) }
                    reglages.smsRepris = true
                }
                if (repertoire.autorise) for (c in base.contacts()) if (c.nom == Repertoire.afficher(c.numero)) repertoire.nom(c.numero)?.let { moteur.renommer(c.numero, it) }
            }
        }
    }

    val smsAutorises
        get() = listOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
            .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    // ------------------------------------------------------------------ Moteur

    override fun change() {
        version.update { it + 1 }
        entraide.aPousser()
        if (smsAutorises) pompe.relancer()
    }

    override fun relaisAnnule(id: ByteArray) = entraide.liaison.noterAnnule(id)
    override fun relaisRecu(id: ByteArray) = entraide.liaison.noterRecu(id)
    override fun cleChangee(c: Contact) { if (c.cleChangee) portee.launch { notifications.cleChangee(c) } }
    override fun messageRecu(c: Contact, m: Message) { portee.launch { notifications.message(c, m) } }

    override fun smsRecu(expediteur: String, transport: Transport, octets: ByteArray, fini: () -> Unit) {
        portee.launch {
            try {
                val numero = repertoire.international(expediteur) ?: return@launch
                moteur.recevoir(numero, transport, octets) { repertoire.nomOuNumero(it) }
            } finally {
                fini()
            }
        }
    }

    override fun ordinaireRecu(expediteur: String, texte: String, fini: () -> Unit) {
        portee.launch {
            try {
                if (!entraide.verificationRecue(expediteur, texte)) recevoirTexte(expediteur, texte)
            } finally {
                fini()
            }
        }
    }

    override fun mmsRecu(expediteur: String?, fini: () -> Unit) {
        portee.launch {
            try {
                recevoirTexte(expediteur ?: "MMS", "MMS reçu. SewaSMS ne peut pas l’ouvrir.")
            } finally {
                fini()
            }
        }
    }

    /** Quand une autre application est celle des SMS du téléphone, elle notifie et enregistre déjà ce texte. */
    private fun recevoirTexte(expediteur: String, texte: String) {
        if (base.contact(repertoire.adresse(expediteur))?.bloque == true) return
        moteur.recevoirOrdinaire(repertoire.adresse(expediteur), texte, smsDuTelephone.parDefaut) { repertoire.nomOuNumero(it) }
        smsDuTelephone.noterReception(expediteur, texte)
    }

    fun supprimerConversation(numero: String) {
        moteur.supprimerConversation(numero)
        smsDuTelephone.effacerConversation(numero)
    }

    fun supprimerMessage(m: Message) {
        moteur.supprimerMessage(m.id)
        smsDuTelephone.effacer(m)
    }

    private suspend fun preparerNette() {
        val t = moteur.nettePreparable() ?: return
        val c = base.contact(t.numero)
        val photo = t.idMessage?.let { photos.original(it) }
        val mode = Mode.parK(t.k)
        val octets = if (c == null || photo == null || mode == null) null else runCatching { Codec.encoder(photo, moteur.budget(c, mode, true)) }.getOrNull()
        moteur.fournirNette(t.id, octets)
    }

    /** Le code à comparer avec un contact, ou null si les clés ne sont pas encore échangées. */
    suspend fun codeVerification(numero: String): List<String>? = withContext(Dispatchers.Default) {
        calcul.withLock {
            val c = base.contact(numero) ?: return@withLock null
            val cle = c.clePublique ?: return@withLock null
            val moi = reglages.maMoitie ?: CodeVerification.moitie(maCle).also { reglages.maMoitie = it }
            val autre = c.moitieCode ?: CodeVerification.moitie(cle).also { moteur.definirMoitie(numero, cle, it) }
            CodeVerification.code(moi, autre)
        }
    }

    // ------------------------------------------------------------------ Arrière-plan

    private fun garderEveillee() {
        try {
            startForegroundService(Intent(this, ServiceEnvoi::class.java))
        } catch (e: IllegalStateException) {
            // Interdit en arrière-plan sur les Android récents : on passe par une tâche.
            TacheEnvoi.programmer(this)
        }
    }

    private fun programmerReveil(date: Long) {
        val i = PendingIntent.getBroadcast(this, 0, Intent(this, Reveil::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val dans = maxOf(5_000, date - System.currentTimeMillis())
        getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + dans, i)
    }
}

/** Lance une action du moteur hors du fil d'affichage. */
fun App.agir(action: App.() -> Unit) { portee.launch { action() } }

val Context.app get() = applicationContext as App
