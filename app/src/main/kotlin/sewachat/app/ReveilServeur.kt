package sewachat.app

import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Le serveur réveille ce téléphone par un signal vide : les nouvelles se lisent ensuite sur le serveur, jamais chez Google. */
class ReveilServeur : FirebaseMessagingService() {
    override fun onMessageReceived(m: RemoteMessage) = app.entraide.reveille()

    override fun onNewToken(jeton: String) {
        if (app.entraide.liaison.active) app.entraide.liaison.jetonReveil = jeton
    }

    companion object {
        /** S'inscrit quand l'entraide est active, se désinscrit quand elle ne l'est plus. */
        fun regler(app: App) {
            // Application construite sans service de notification, ou essais.
            if (FirebaseApp.getApps(app).isEmpty() || app.entraide.repertoireEssai != null) return
            val liaison = app.entraide.liaison
            val service = FirebaseMessaging.getInstance()
            if (liaison.active) {
                if (!service.isAutoInitEnabled) service.isAutoInitEnabled = true
                service.token.addOnSuccessListener { if (liaison.active) liaison.jetonReveil = it }
            } else if (service.isAutoInitEnabled || liaison.jetonReveil != null) {
                service.isAutoInitEnabled = false
                service.deleteToken()
                liaison.jetonReveil = null
            }
        }
    }
}
