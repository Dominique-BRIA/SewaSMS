package sewachat.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sewachat.app.ui.*

class MainActivity : ComponentActivity() {
    private val autorise = mutableStateOf(false)

    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        autorise.value = app.smsAutorises
        if (etat == null) suivre(intent)
        setContent {
            val choix by app.reglages.choix.collectAsStateWithLifecycle()
            val sombre = estSombre(choix.theme)
            // La photo en plein écran est toujours sur fond sombre.
            val barresSombres = sombre || app.navigation.pile.last() is Ecran.PleinEcran
            LaunchedEffect(barresSombres) {
                // En haut, l'en-tête est noir dans les deux thèmes.
                enableEdgeToEdge(
                    SystemBarStyle.dark(Color.TRANSPARENT),
                    if (barresSombres) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                )
            }
            ThemeSewaSMS(sombre) {
                Box(Modifier.fillMaxSize().background(couleurs.fond)) {
                    if (!autorise.value) PremiereOuverture { verifier() } else Contenu(app.navigation)
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Contenu(n: Navigation) {
        BackHandler(n.pile.size > 1) { n.retour() }
        when (val e = n.pile.last()) {
            Ecran.Conversations -> EcranConversations(n)
            is Ecran.Conversation -> EcranConversation(n, e.numero, e.texte)
            is Ecran.EnvoiPhoto -> EcranEnvoiPhoto(n, e.numero, e.uri)
            Ecran.NouveauMessage -> EcranNouveauMessage(n)
            is Ecran.Fiche -> EcranFiche(n, e.numero)
            is Ecran.Verification -> EcranVerification(n, e.numero)
            is Ecran.PleinEcran -> EcranPleinEcran(n, e.idMessage)
            Ecran.Parametres -> EcranParametres(n)
            Ecran.Performances -> EcranPerformances(n)
            Ecran.Entraide -> EcranEntraide(n)
            Ecran.VerifierNumero -> EcranVerifierNumero(n)
            Ecran.Aider -> EcranAider(n)
            Ecran.SmsOfferts -> EcranSmsOfferts(n)
            Ecran.Famille -> EcranFamille(n)
            Ecran.Contester -> EcranContester(n)
            is Ecran.Signaler -> EcranSignaler(n, e.numero, e.idMessage)
        }
    }

    private fun verifier() {
        autorise.value = app.smsAutorises
        if (autorise.value) app.pompe.relancer()
    }

    override fun onResume() {
        super.onResume()
        verifier()
        app.synchroniser()
    }

    override fun onStart() {
        super.onStart()
        app.entraide.visible = true
        app.entraide.reprendre()
    }

    override fun onStop() {
        app.entraide.visible = false
        super.onStop()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        suivre(i)
    }

    private fun suivre(i: Intent?) {
        i?.getStringExtra(Notifications.NUMERO)?.let { app.navigation.accueil(Ecran.Conversation(it)) }
        // « Envoyer un SMS » touché dans une autre application : rien ne part sans un geste de l'utilisateur.
        val lien = LienSms.lire(i) ?: return
        if (lien.adresse.isEmpty()) return app.navigation.accueil(Ecran.NouveauMessage)
        lifecycleScope.launch {
            val numero = withContext(Dispatchers.IO) { app.repertoire.adresse(lien.adresse).also { app.moteur.ouvrir(it, app.repertoire.nomOuNumero(it)) } }
            app.navigation.accueil(Ecran.Conversation(numero, lien.texte))
        }
    }
}
