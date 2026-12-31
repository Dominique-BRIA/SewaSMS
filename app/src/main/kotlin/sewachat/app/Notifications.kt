package sewachat.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import sewachat.protocole.Contact
import sewachat.protocole.EtatMessage
import sewachat.protocole.EtatNette
import sewachat.protocole.Genre
import sewachat.protocole.Message

class Notifications(private val c: Context) {
    private val g = c.getSystemService(NotificationManager::class.java)

    /** Conversation affichée à l'écran : inutile d'y notifier quoi que ce soit. */
    @Volatile var visible: String? = null

    init {
        g.createNotificationChannel(NotificationChannel("messages", "Messages", NotificationManager.IMPORTANCE_HIGH))
        g.createNotificationChannel(NotificationChannel("envoi", "Envoi en cours", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        g.createNotificationChannel(NotificationChannel("entraide", "Entraide", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
    }

    private fun ouvrir(numero: String?) = PendingIntent.getActivity(
        c, numero.hashCode(), Intent(c, MainActivity::class.java).putExtra(NUMERO, numero).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun envoi(): Notification = Notification.Builder(c, "envoi").setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("SewaSMS échange des SMS").setContentIntent(ouvrir(null)).setOngoing(true).build()

    /** Affichée tant que ce téléphone est prêt à aider. [offerts] : SMS envoyés pour les autres aujourd'hui. */
    fun entraide(offerts: Int): Notification = Notification.Builder(c, "entraide").setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Entraide (Sewa) active").setContentText(if (offerts == 0) "Aucun SMS offert aujourd’hui" else "$offerts SMS offerts aujourd’hui")
        .setContentIntent(ouvrir(null)).setOngoing(true).setOnlyAlertOnce(true).build()

    fun afficherEntraide(offerts: Int) = g.notify(ENTRAIDE, entraide(offerts))

    fun cleChangee(k: Contact) = afficher(k, "A changé de téléphone. Ouvrez pour continuer.")

    fun message(k: Contact, m: Message) = afficher(
        k,
        when {
            m.genre == Genre.IMAGE && m.nette == EtatNette.OBTENUE -> "Version nette reçue"
            m.genre == Genre.IMAGE -> "Photo reçue"
            m.genre == Genre.VOIX -> "Message vocal reçu"
            m.etat == EtatMessage.ILLISIBLE -> "Message illisible sur ce téléphone"
            c.app.reglages.choix.value.texteNotifie -> m.texte
            else -> "Nouveau message"
        },
    )

    private fun afficher(k: Contact, texte: String) {
        if (visible == k.numero) return
        g.notify(
            k.numero, MESSAGE,
            Notification.Builder(c, "messages").setSmallIcon(R.drawable.ic_notification).setContentTitle(k.nom).setContentText(texte)
                .setStyle(Notification.BigTextStyle().bigText(texte)).setContentIntent(ouvrir(k.numero)).setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE).build(),
        )
    }

    fun effacer(numero: String) = g.cancel(numero, MESSAGE)

    companion object {
        const val NUMERO = "numero"
        const val ENVOI = 1
        const val ENTRAIDE = 3
        private const val MESSAGE = 2
    }
}
