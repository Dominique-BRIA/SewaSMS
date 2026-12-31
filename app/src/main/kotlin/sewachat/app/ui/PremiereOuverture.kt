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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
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
    Column(Modifier.fillMaxSize().background(Noir).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.pigeon), null, Modifier.weight(1f, fill = false).widthIn(max = 420.dp).fillMaxWidth(), contentScale = ContentScale.Fit)
            Text(
                "SewaSmS", Modifier.padding(top = 24.dp).semantics { heading() }, style = Style.geant.copy(fontSize = with(LocalDensity.current) { 60.dp.toSp() }, letterSpacing = (-0.02).em),
                color = Color.White, maxLines = 1,
            )
        }
        Column(Modifier.background(couleurs.fond).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 20.dp)) {
            if (refuse) {
                Text("Sans accès aux SMS, SewaSmS ne peut rien envoyer ni recevoir.", style = Style.titre, color = couleurs.texte)
                Text("Dans les réglages, ouvrez « Autorisations », puis « SMS ».", Modifier.padding(top = 12.dp), style = Style.normal, color = couleurs.secondaire)
                if (Build.VERSION.SDK_INT >= 33) Text(
                    "Si ce choix est grisé, touchez d’abord le menu en haut à droite, puis « Autoriser les paramètres restreints ».",
                    Modifier.padding(top = 8.dp), style = Style.moyen, color = couleurs.secondaire,
                )
            } else {
                Text("Toute la famille, en image et en voix, par SMS.", style = Style.accroche, color = couleurs.texte)
                Text("Envoyez une photo et votre voix à ceux que vous aimez avec Sewa.", Modifier.padding(top = 12.dp), style = Style.normal, color = couleurs.secondaire)
            }
            Spacer(Modifier.height(24.dp))
            BoutonPrincipal(if (refuse) "Ouvrir les réglages" else "Commencer", Modifier.fillMaxWidth()) {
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
            if (!refuse) Text(
                "Les messages utilisent les SMS de votre forfait. Votre téléphone va vous demander l’accès aux SMS, puis aux notifications.",
                Modifier.padding(top = 16.dp), style = Style.petit, color = couleurs.secondaire,
            )
        }
    }
}
