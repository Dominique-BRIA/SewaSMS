package sewachat.app

import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Garde l'application active tant que la pompe a du travail. */
class ServiceEnvoi : Service() {
    private var attente: Job? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, drapeaux: Int, id: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, Notifications.ENVOI, app.notifications.envoi(), type)
        } catch (e: IllegalStateException) {
            Log.w("SewaSMS", "Service refusé", e)
            TacheEnvoi.programmer(this)
            stopSelf()
            return START_NOT_STICKY
        }
        attente?.cancel()
        attente = app.portee.launch {
            app.pompe.occupee.first { !it }
            stopSelfResult(id)
        }
        return START_NOT_STICKY
    }

    /** Android 15 limite la durée totale de ce type de service. */
    override fun onTimeout(id: Int, type: Int) {
        TacheEnvoi.programmer(this)
        stopSelf()
    }

    override fun onDestroy() {
        attente?.cancel()
        super.onDestroy()
    }
}

/** Garde ce téléphone joignable tant qu'il aide les autres. */
class ServiceEntraide : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, drapeaux: Int, id: Int): Int {
        try {
            val type = when {
                Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
                Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                else -> 0
            }
            ServiceCompat.startForeground(this, Notifications.ENTRAIDE, app.notifications.entraide(app.entraide.offerts), type)
        } catch (e: IllegalStateException) {
            // Refusé en arrière-plan : il démarrera à la prochaine ouverture de l'application.
            Log.w("SewaSMS", "Service de l'entraide refusé", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!app.entraide.aide) stopSelf()
        return START_STICKY
    }
}

class TacheEnvoi : JobService() {
    private var attente: Job? = null

    override fun onStartJob(p: JobParameters): Boolean {
        if (!app.smsAutorises) return false
        enCours = true
        app.pompe.relancer()
        attente = app.portee.launch {
            app.pompe.occupee.first { !it }
            enCours = false
            jobFinished(p, false)
        }
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean {
        attente?.cancel()
        enCours = false
        return app.pompe.occupee.value
    }

    companion object {
        private const val ID = 1
        @Volatile private var enCours = false

        fun programmer(c: Context) {
            val s = c.getSystemService(JobScheduler::class.java)
            if (enCours || s.getPendingJob(ID) != null) return
            val b = JobInfo.Builder(ID, ComponentName(c, TacheEnvoi::class.java))
            if (Build.VERSION.SDK_INT >= 31) b.setExpedited(true) else b.setOverrideDeadline(0)
            s.schedule(b.build())
        }
    }
}

/** Délai écoulé, redémarrage du téléphone ou mise à jour : la pompe reprend. */
class Reveil : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (c.app.smsAutorises) c.app.pompe.relancer()
        c.app.entraide.reprendre()
    }
}
