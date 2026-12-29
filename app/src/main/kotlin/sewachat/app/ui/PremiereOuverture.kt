package sewachat.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sewachat.app.R
import sewachat.app.app

@Composable
fun PremiereOuverture(verifier: () -> Unit) {
    val activite = LocalActivity.current as Activity
    var refuse by rememberSaveable { mutableStateOf(false) }
    val demande = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refuse = !activite.app.smsAutorises
        verifier()
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 72.dp, bottom = 16.dp)) {
            Text("SewaChat", Modifier.semantics { heading() }, style = Style.grand, color = couleurs.texte)
            Text("Des messages et des photos par SMS, sans Internet.", Modifier.padding(top = 8.dp, bottom = 40.dp), style = Style.normal, color = couleurs.texte)
            if (refuse) {
                Text("Sans cet accès, SewaChat ne peut rien envoyer ni recevoir.", style = Style.fort, color = couleurs.texte)
                Text(
                    "Dans les réglages, ouvrez « Autorisations », puis « SMS ».",
                    Modifier.padding(top = 8.dp), style = Style.normal, color = couleurs.secondaire,
                )
                if (Build.VERSION.SDK_INT >= 33) Text(
                    "Si ce choix est grisé, touchez d’abord le menu en haut à droite, puis « Autoriser les paramètres restreints ». Android le demande pour les applications installées hors du Play Store.",
                    Modifier.padding(top = 8.dp), style = Style.normal, color = couleurs.secondaire,
                )
            } else {
                Point(R.drawable.ic_message_square, "Des SMS de votre forfait", "Leur nombre est affiché avant chaque envoi.")
                Point(R.drawable.ic_users, "À deux", "Votre correspondant doit aussi avoir SewaChat.")
                Point(R.drawable.ic_smartphone, "Votre application SMS ne change pas", "Vos SMS habituels y restent.")
            }
        }
        if (!refuse) Text(
            "Votre téléphone va vous demander d’autoriser l’envoi et la réception de SMS, puis les notifications.",
            Modifier.fillMaxWidth().padding(vertical = 8.dp), style = Style.petit, color = couleurs.secondaire, textAlign = TextAlign.Center,
        )
        BoutonPrincipal(if (refuse) "Ouvrir les réglages" else "Autoriser les SMS", Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            if (refuse) activite.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activite.packageName, null)))
            else demande.launch(
                buildList {
                    add(Manifest.permission.SEND_SMS)
                    add(Manifest.permission.RECEIVE_SMS)
                    if (Build.VERSION.SDK_INT == 26) add(Manifest.permission.READ_PHONE_STATE)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }.toTypedArray(),
            )
        }
    }
}

@Composable
private fun Point(@DrawableRes icone: Int, titre: String, texte: String) = Row(Modifier.padding(bottom = 24.dp)) {
    Icone(icone, 24.dp)
    Column(Modifier.padding(start = 16.dp)) {
        Text(titre, style = Style.fort, color = couleurs.texte)
        Text(texte, style = Style.moyen, color = couleurs.secondaire)
    }
}
