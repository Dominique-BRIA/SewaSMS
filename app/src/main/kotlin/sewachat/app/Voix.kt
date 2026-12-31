package sewachat.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import sewachat.codec.CodecVoix
import sewachat.protocole.Mode
import sewachat.protocole.Moteur
import sewachat.protocole.Voix
import kotlin.concurrent.thread
import kotlin.math.sqrt

/** Une voix prête à écouter. [niveaux] : la hauteur des barres, de 0 à 1. */
class Vocal(val son: ShortArray) {
    val niveaux: List<Float> = niveaux(son)
    val duree get() = son.size / (CodecVoix.FREQUENCE / 1000)

    companion object {
        private const val BARRES = 28

        private fun niveaux(son: ShortArray): List<Float> {
            val n = maxOf(1, son.size / BARRES)
            val r = List(BARRES) { b -> niveau(son, minOf(b * n, son.size), minOf((b + 1) * n, son.size)) }
            val max = r.max()
            return if (max <= 0f) r else r.map { it / max }
        }

        fun niveau(son: ShortArray, de: Int, a: Int): Float {
            if (a <= de) return 0f
            var s = 0.0
            for (i in de until a) s += son[i].toDouble() * son[i]
            return sqrt(s / (a - de)).toFloat() / 32768f
        }
    }
}

/** Les voix reçues et envoyées, relues depuis leur fichier. */
class Vocaux(private val base: BaseSqlite) {
    private val memoire = object : LruCache<String, Vocal>(8 * 1024 * 1024) {
        override fun sizeOf(k: String, v: Vocal) = 2 * v.son.size
    }

    fun dejaLu(nom: String): Vocal? = memoire[nom]
    fun lire(nom: String): Vocal? = memoire[nom] ?: base.lireImage(nom)?.let { CodecVoix.decoder(it) }?.let { Vocal(it) }?.also { memoire.put(nom, it) }
}

class Enregistreur(private val contexte: Context) {
    /** [niveaux] : les derniers niveaux du micro, du plus ancien au plus récent. */
    class Etat(val duree: Int, val niveaux: List<Float>)

    private class Prise {
        val son = ShortArray(Voix.DUREE_MAX / 1000 * CodecVoix.FREQUENCE)
        @Volatile var n = 0
        @Volatile var active = true
        var fil: Thread? = null
    }

    private val _etat = MutableStateFlow<Etat?>(null)
    /** Null quand le micro est fermé. */
    val etat: StateFlow<Etat?> = _etat
    private var prise: Prise? = null

    val autorise get() = simulation != null || contexte.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Faux si le micro n'est pas disponible, par exemple pendant un appel. */
    @Synchronized
    fun demarrer(): Boolean {
        abandonner()
        val simule = simulation
        val micro = if (simule == null) ouvrir() else null
        if (micro == null && simule == null) return false
        val p = Prise()
        prise = p
        _etat.value = Etat(0, emptyList())
        p.fil = thread(name = "micro") {
            val niveaux = ArrayDeque<Float>()
            val filtre = micro?.takeIf { NoiseSuppressor.isAvailable() }?.let { runCatching { NoiseSuppressor.create(it.audioSessionId)?.apply { enabled = true } }.getOrNull() }
            while (p.active && p.n < p.son.size) {
                val voulu = minOf(PAS, p.son.size - p.n)
                val lu = if (micro != null) micro.read(p.son, p.n, voulu) else simule!!.let { s ->
                    Thread.sleep(PAS * 1000L / CodecVoix.FREQUENCE)
                    for (i in 0 until voulu) p.son[p.n + i] = s[(p.n + i) % s.size]
                    voulu
                }
                if (lu <= 0) break
                niveaux.addLast(minOf(1f, sqrt(Vocal.niveau(p.son, p.n, p.n + lu) * 4)))
                if (niveaux.size > BARRES) niveaux.removeFirst()
                p.n += lu
                if (p.active) _etat.value = Etat(p.n / (CodecVoix.FREQUENCE / 1000), niveaux.toList())
            }
            filtre?.release()
            micro?.run {
                runCatching { stop() }
                release()
            }
        }
        return true
    }

    /** Ferme le micro et rend ce qu'il a entendu. */
    @Synchronized
    fun arreter(): ShortArray? {
        val p = prise ?: return null
        abandonner()
        p.fil?.join(1000)
        return p.son.copyOf(p.n)
    }

    @Synchronized
    fun abandonner() {
        prise?.active = false
        prise = null
        _etat.value = null
    }

    @SuppressLint("MissingPermission")
    private fun ouvrir(): AudioRecord? {
        if (!autorise) return null
        return try {
            val min = AudioRecord.getMinBufferSize(CodecVoix.FREQUENCE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord(MediaRecorder.AudioSource.MIC, CodecVoix.FREQUENCE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8 * PAS))
            if (r.state == AudioRecord.STATE_INITIALIZED) r.startRecording()
            if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) r else {
                r.release()
                null
            }
        } catch (e: RuntimeException) {
            Log.w("SewaChat", "Micro indisponible", e)
            null
        }
    }

    companion object {
        private const val PAS = 1280 // 80 ms
        const val BARRES = 28

        /** Pour les essais : ce son remplace le micro. */
        @Volatile var simulation: ShortArray? = null
    }
}

/** Le message vocal en préparation. Il survit à une rotation du téléphone. */
class Dictee(private val app: App) {
    enum class Etape { MICRO, PREPARATION, PRETE }

    /** [tenu] : le doigt est resté sur le micro ; le lever envoie le message. */
    class Etat(val numero: String, val etape: Etape, val tenu: Boolean = false, val octets: ByteArray? = null, val vocal: Vocal? = null)

    private val _etat = MutableStateFlow<Etat?>(null)
    val etat: StateFlow<Etat?> = _etat

    /** Ce qui a empêché le dernier enregistrement. */
    val avis = MutableStateFlow<String?>(null)

    fun commencer(numero: String) {
        app.lecteur.arreter()
        avis.value = null
        if (app.enregistreur.demarrer()) _etat.value = Etat(numero, Etape.MICRO, tenu = true)
        else {
            _etat.value = null
            avis.value = "Le micro n’est pas disponible. Terminez l’appel ou fermez l’application qui l’utilise."
        }
    }

    /** L'enregistrement continue sans le doigt. */
    fun liberer() { _etat.value?.takeIf { it.etape == Etape.MICRO }?.let { _etat.value = Etat(it.numero, Etape.MICRO) } }

    /** Ferme le micro et comprime la voix. [apres] la reçoit si elle est prête, hors du fil d'affichage. */
    fun terminer(apres: ((ByteArray) -> Unit)? = null) {
        val e = _etat.value?.takeIf { it.etape == Etape.MICRO } ?: return
        val attente = Etat(e.numero, Etape.PREPARATION)
        _etat.value = attente
        app.portee.launch {
            val son = app.enregistreur.arreter()
            val c = app.base.contact(e.numero)
            val octets = if (son == null || c == null) null
            else CodecVoix.encoder(son, app.reglages.choix.value.voix.q, c.transport.capacite, Moteur.SURCOUT, app.moteur.budget(c, Mode.DETAILLEE))
            val vocal = octets?.takeIf { it.isNotEmpty() }?.let { CodecVoix.decoder(it) }?.let { Vocal(it) }
            // Abandonné pendant ce temps.
            if (_etat.value !== attente) return@launch
            if (vocal == null) {
                _etat.value = null
                avis.value = if (octets?.isEmpty() == true) "Aucune voix entendue. Parlez plus près du téléphone." else "Le message vocal n’a pas pu être préparé. Recommencez."
            } else {
                _etat.value = Etat(e.numero, Etape.PRETE, octets = octets, vocal = vocal)
                apres?.invoke(octets)
            }
        }
    }

    fun abandonner() {
        _etat.value = null
        app.enregistreur.abandonner()
        app.lecteur.arreter()
    }
}

/** Lit une seule voix à la fois. */
class Lecteur(contexte: Context, private val portee: CoroutineScope) {
    data class Etat(val cle: Any, val position: Float, val enLecture: Boolean)

    private val _etat = MutableStateFlow<Etat?>(null)
    val etat: StateFlow<Etat?> = _etat
    private val audio = contexte.getSystemService(AudioManager::class.java)
    private val usage = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val priorite = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(usage)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()
    private var piste: AudioTrack? = null
    private var suivi: Job? = null
    private var depart = 0

    /** Lance la lecture, la met en pause ou la reprend. */
    @Synchronized
    fun basculer(cle: Any, v: Vocal) {
        val e = _etat.value
        if (e?.cle == cle && e.enLecture) return pause()
        lire(cle, v, if (e?.cle == cle) e.position else 0f)
    }

    @Synchronized
    private fun lire(cle: Any, v: Vocal, position: Float) {
        arreter()
        depart = (position * v.son.size).toInt().coerceIn(0, v.son.size - 1)
        val reste = v.son.size - depart
        val p = AudioTrack.Builder().setAudioAttributes(usage)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(CodecVoix.FREQUENCE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(2 * reste).build()
        p.write(v.son, depart, reste)
        audio.requestAudioFocus(priorite)
        piste = p
        _etat.value = Etat(cle, depart.toFloat() / v.son.size, true)
        p.play()
        suivi = portee.launch {
            while (true) {
                delay(50)
                if (!avancer(p, cle, v.son.size, reste)) break
            }
        }
    }

    @Synchronized
    private fun avancer(p: AudioTrack, cle: Any, total: Int, reste: Int): Boolean {
        if (piste !== p) return false
        val lu = p.playbackHeadPosition
        if (lu >= reste) {
            arreter()
            return false
        }
        _etat.value = Etat(cle, (depart + lu).toFloat() / total, true)
        return true
    }

    @Synchronized
    fun pause() {
        val e = _etat.value ?: return
        arreter()
        _etat.value = e.copy(enLecture = false)
    }

    @Synchronized
    fun arreter() {
        suivi?.cancel()
        piste?.run {
            runCatching { stop() }
            release()
        }
        if (piste != null) audio.abandonAudioFocusRequest(priorite)
        piste = null
        _etat.value = null
    }
}
