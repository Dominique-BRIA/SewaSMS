package sewachat.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sewachat.app.R
import sewachat.app.agir
import sewachat.codec.Codec
import sewachat.protocole.Mode

val Mode.libelle
    get() = when (this) {
        Mode.APERCU -> "Aperçu"
        Mode.ECONOMIQUE -> "Économique"
        Mode.NORMALE -> "Normale"
        Mode.DETAILLEE -> "Détaillée"
    }

private class Prete(val octets: ByteArray, val image: Bitmap)

@Composable
fun EcranEnvoiPhoto(n: Navigation, numero: String, uri: Uri) {
    val app = application
    val contact by donnees(null, numero) { base.contact(numero) }
    val choix = remember { app.reglages.choix.value }
    var mode by rememberSaveable { mutableStateOf(choix.qualite) }
    var nette by rememberSaveable { mutableStateOf(choix.nette) }
    var photo by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var erreur by remember(uri) { mutableStateOf<String?>(null) }
    var avertir by remember { mutableStateOf(false) }
    val pretes = remember(uri) { mutableStateMapOf<Mode, Prete>() }
    val c = contact

    LaunchedEffect(uri) {
        photo = withContext(Dispatchers.IO) { runCatching { app.photos.ouvrir(uri) }.getOrNull() }
        if (photo == null) erreur = "Cette photo ne peut pas être ouverte. Choisissez-en une autre."
    }
    LaunchedEffect(photo, mode, c?.voie) {
        val p = photo ?: return@LaunchedEffect
        if (c == null || pretes[mode] != null) return@LaunchedEffect
        val m = mode
        val r = withContext(Dispatchers.Default) {
            runCatching { Codec.encoder(p, app.moteur.budget(c, m))?.let { o -> Codec.decoder(o)?.let { Prete(o, it) } } }.getOrNull()
        }
        if (r != null) pretes[m] = r else erreur = "La photo n’a pas pu être préparée. Choisissez une autre qualité."
    }

    Column(Modifier.fillMaxSize()) {
        Barre("Envoyer une photo", c?.let { "À ${it.nom}" }, n::retour, fermer = true)
        if (c == null) return@Column
        val qui = prenom(c.nom)
        val prete = pretes[mode]
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Box(Modifier.fillMaxWidth().height(232.dp).clip(RoundedCornerShape(Rayon.photo)).background(couleurs.creux), Alignment.Center) {
                (prete?.image ?: photo)?.let {
                    Image(
                        it.asImageBitmap(), "La photo telle qu’elle sera reçue", Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                        alpha = if (prete == null) 0.4f else 1f,
                    )
                }
                if (prete == null) Text(
                    if (erreur == null) "Préparation de la photo" else erreur!!,
                    Modifier.padding(16.dp).background(couleurs.surface, RoundedCornerShape(Rayon.photo)).padding(horizontal = 12.dp, vertical = 8.dp),
                    style = Style.moyen, color = couleurs.texte, textAlign = TextAlign.Center,
                )
            }
            Text(
                if (prete != null) "La photo telle ${avec("que", qui)} la recevra" else " ", Modifier.fillMaxWidth().padding(vertical = 8.dp), style = Style.petit, color = couleurs.secondaire,
                textAlign = TextAlign.Center,
            )
            Text("Qualité", style = Style.fort, color = couleurs.texte)
            Column(Modifier.selectableGroup()) {
                for (m in Mode.entries) LigneQualite(m, app.moteur.nbSmsImage(c, m) - app.moteur.premierContact(c), m == mode) {
                    erreur = null
                    mode = m
                }
            }
            if (app.moteur.premierContact(c) > 0) Text("Premier message : 1 SMS de plus.", Modifier.padding(top = 8.dp), style = Style.petit, color = couleurs.secondaire)
            if (mode == Mode.APERCU) Interrupteur(
                "Autoriser la version nette", "$qui pourra la demander pendant 7 jours : ${sms(app.moteur.nbSmsImage(c, Mode.NORMALE) - app.moteur.premierContact(c))} de plus", nette, Modifier.padding(top = 4.dp),
            ) { nette = it }
        }
        fun envoyer() {
            val p = photo ?: return
            val o = prete ?: return
            val m = mode
            val max = if (nette && m == Mode.APERCU) Mode.NORMALE else null
            app.agir {
                val id = moteur.envoyerImage(numero, o.octets, m, max)
                if (id != null && max != null) photos.garderOriginal(id, p)
            }
            n.retour()
        }
        val cout = sms(app.moteur.nbSmsImage(c, mode))
        BoutonPrincipal(
            "Envoyer $cout", Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), R.drawable.ic_send_horizontal, actif = prete != null && c.peutComposer,
        ) { if (c.peutEcrire) envoyer() else avertir = true }
        if (avertir) Confirmation(
            "Envoyer la photo", "$qui ne verra cette photo que si SewaSmS est installé sur son téléphone. Sinon, des SMS illisibles s’afficheront. Elle part sans chiffrement.",
            "Envoyer quand même, $cout", "Annuler", { avertir = false }, efface = false,
        ) { envoyer() }
    }
}

@Composable
fun LigneQualite(m: Mode, nb: Int, choisi: Boolean, choisir: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(choisi, role = Role.RadioButton, onClick = choisir).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(choisi, null, colors = RadioButtonDefaults.colors(couleurs.actionTexte, couleurs.bordureChamp))
        Text(m.libelle, Modifier.padding(start = 8.dp).weight(1f), style = if (choisi) Style.fort else Style.normal, color = couleurs.texte, maxLines = 1)
        Text(dureeEnvoi(nb), Modifier.padding(horizontal = 8.dp), style = Style.petit, color = couleurs.secondaire)
        Text(sms(nb), Modifier.widthIn(min = 56.dp), style = Style.moyenFort, color = couleurs.texte, textAlign = TextAlign.End)
    }
    HorizontalDivider(color = couleurs.bordure)
}
