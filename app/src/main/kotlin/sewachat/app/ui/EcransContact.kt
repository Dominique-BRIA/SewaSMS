package sewachat.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sewachat.app.Fiche
import sewachat.app.R
import sewachat.app.Repertoire
import sewachat.app.agir
import sewachat.protocole.*

// ---------------------------------------------------------------------- Nouveau message

private class Annuaire(val sewachat: List<Contact>, val invites: List<Contact>, val autres: List<Fiche>)

@Composable
fun EcranNouveauMessage(n: Navigation) {
    val app = application
    var recherche by rememberSaveable { mutableStateOf("") }
    var autorise by remember { mutableStateOf(app.repertoire.autorise) }
    val demande = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { autorise = it }
    val fiches by produceState<List<Fiche>?>(null, autorise) { value = withContext(Dispatchers.IO) { runCatching { app.repertoire.tous() }.getOrDefault(emptyList()) } }
    val connus by donnees<List<Contact>?>(null) { base.contacts() }
    val tout = connus?.let { k ->
        fiches?.let { f ->
            fun garde(nom: String, numero: String) = recherche.isBlank() || nom.contains(recherche, true) || numero.contains(recherche.filter { it.isDigit() }.ifEmpty { "-" })
            val c = k.filter { garde(it.nom, it.numero) }.sortedBy { it.nom.lowercase() }
            val numeros = k.map { it.numero }.toSet()
            Annuaire(c.filter { it.etat != EtatContact.INVITE && it.etat != EtatContact.INVITANT }, c.filter { it.etat == EtatContact.INVITE }, f.filter { it.numero !in numeros && garde(it.nom, it.numero) })
        }
    }
    // Un numéro tapé qui n'est dans aucune liste.
    val tape = recherche.takeIf { r -> r.count { it.isDigit() } >= 8 && r.all { it.isDigit() || it in "+ .-()" } }?.let { app.repertoire.international(it) }
        ?.takeIf { t -> tout != null && (tout.sewachat + tout.invites).none { it.numero == t } && tout.autres.none { it.numero == t } }

    Column(Modifier.fillMaxSize()) {
        Barre("Nouveau message", retour = n::retour)
        Champ(recherche, "Nom ou numéro", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), R.drawable.ic_search) { recherche = it }
        if (tout == null) return@Column
        LazyColumn(Modifier.weight(1f).imePadding(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            tape?.let { t -> item(key = "tape") { LigneInviter(Repertoire.afficher(t), "Nouveau numéro") { app.agir { moteur.inviter(t, Repertoire.afficher(t)) }; recherche = "" } } }
            if (tout.sewachat.isNotEmpty()) item(key = "s") { Titre("Sur SewaChat") }
            items(tout.sewachat, key = { it.numero }) { c -> LigneContact(c.nom, Repertoire.afficher(c.numero)) { n.remplacer(Ecran.Conversation(c.numero)) } }
            if (tout.invites.isNotEmpty() || tout.autres.isNotEmpty()) item(key = "a") { Titre("Autres contacts") }
            items(tout.invites, key = { it.numero }) { c ->
                val etat = when {
                    c.dateInvitation == 0L -> "Envoi de l’invitation"
                    c.dateInvitation < 0 -> "Invitation non envoyée"
                    jour(c.dateInvitation) == "Aujourd’hui" -> "Invitation envoyée à ${heure(c.dateInvitation)}"
                    jour(c.dateInvitation) == "Hier" -> "Invitation envoyée hier"
                    else -> "Invitation envoyée le ${jour(c.dateInvitation)}"
                }
                // Laisser le temps à la personne de répondre avant de proposer une relance.
                val relance = c.dateInvitation < 0 || c.dateInvitation > 0 && System.currentTimeMillis() - c.dateInvitation > 2 * Moteur.MINUTE
                LigneInviter(c.nom, etat, "Relancer, 1 SMS".takeIf { relance }) { app.agir { moteur.inviter(c.numero, c.nom) } }
            }
            items(tout.autres, key = { it.numero }) { f -> LigneInviter(f.nom, Repertoire.afficher(f.numero)) { app.agir { moteur.inviter(f.numero, f.nom) } } }
            if (!autorise) item(key = "autoriser") {
                Column(Modifier.padding(16.dp)) {
                    Text("Tapez un numéro, ou affichez les contacts de votre téléphone. Ils ne quittent pas ce téléphone.", style = Style.moyen, color = couleurs.secondaire)
                    BoutonSecond("Afficher mes contacts", Modifier.padding(top = 12.dp)) { demande.launch(Manifest.permission.READ_CONTACTS) }
                }
            } else if (tape == null && tout.sewachat.isEmpty() && tout.invites.isEmpty() && tout.autres.isEmpty()) item(key = "rien") {
                Text(if (recherche.isBlank()) "Aucun contact. Tapez un numéro pour inviter quelqu’un." else "Aucun contact trouvé. Tapez un numéro complet.", Modifier.padding(16.dp), style = Style.normal, color = couleurs.secondaire)
            }
            item(key = "aide") {
                Text("La personne invitée doit déjà avoir SewaChat : sinon, elle ne voit pas l’invitation.", Modifier.padding(16.dp), style = Style.petit, color = couleurs.secondaire)
            }
        }
    }
}

@Composable
private fun LigneContact(nom: String, detail: String, action: (@Composable () -> Unit)? = null, ouvrir: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().then(if (ouvrir != null) Modifier.clickable(onClick = ouvrir) else Modifier).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Avatar(nom)
    Column(Modifier.weight(1f).padding(start = 12.dp)) {
        Text(nom, style = Style.fort, color = couleurs.texte, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, style = Style.moyen, color = couleurs.secondaire, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    action?.invoke()
}

@Composable
private fun LigneInviter(nom: String, detail: String, bouton: String? = "Inviter, 1 SMS", inviter: () -> Unit) =
    LigneContact(nom, detail, bouton?.let { { BoutonLien(it, action = inviter) } }, null)

// ---------------------------------------------------------------------- Fiche du contact

val Transport.libelle
    get() = when (this) {
        Transport.BINAIRE -> "Standard"
        Transport.UNICODE -> "Secours 1"
        Transport.SIMPLE -> "Secours 2"
    }

@Composable
fun EcranFiche(n: Navigation, numero: String) {
    val app = application
    val contact by donnees(null, numero) { base.contact(numero) }
    val photos by donnees(emptyList<Message>(), numero) { base.messages(numero).filter { it.image != null }.reversed() }
    val messages by donnees(0, numero) { base.messages(numero).size }
    var supprimer by remember { mutableStateOf(false) }
    val c = contact

    Column(Modifier.fillMaxSize()) {
        Barre("Contact", retour = n::retour)
        if (c == null) return@Column
        val qui = prenom(c.nom)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(c.nom, 80.dp, Style.chiffres)
                Text(c.nom, Modifier.padding(top = 8.dp, start = 16.dp, end = 16.dp), style = Style.titre, color = couleurs.texte, textAlign = TextAlign.Center)
                Text(Repertoire.afficher(numero), style = Style.moyen, color = couleurs.secondaire)
            }
            when (c.etat) {
                EtatContact.NON_VERIFIE -> Carte {
                    Column(Modifier.padding(16.dp)) {
                        Text("Contact non vérifié", style = Style.fort, color = couleurs.texte)
                        Text("Comparez un code de vive voix pour être sûr que vous écrivez bien à $qui.", Modifier.padding(top = 4.dp, bottom = 12.dp), style = Style.moyen, color = couleurs.secondaire)
                        BoutonPrincipal("Vérifier le contact", Modifier.fillMaxWidth(), R.drawable.ic_shield_check) { n.aller(Ecran.Verification(numero)) }
                    }
                }
                EtatContact.VERIFIE -> Carte(Modifier.clickable(onClickLabel = "Revoir le code") { n.aller(Ecran.Verification(numero)) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icone(R.drawable.ic_shield_check, 24.dp)
                        Text("Contact vérifié", Modifier.padding(start = 12.dp), style = Style.fort, color = couleurs.texte)
                    }
                }
                EtatContact.SUSPENDU -> Carte {
                    Column(Modifier.padding(16.dp)) {
                        Text("Envoi suspendu", style = Style.fort, color = couleurs.erreur)
                        Text("Les codes étaient différents. Refaites l’invitation, puis comparez à nouveau.", Modifier.padding(top = 4.dp, bottom = 12.dp), style = Style.moyen, color = couleurs.secondaire)
                        BoutonPrincipal("Refaire l’invitation, 1 SMS", Modifier.fillMaxWidth()) { app.agir { moteur.inviter(numero, c.nom) } }
                    }
                }
                else -> Unit
            }
            if (photos.isNotEmpty()) {
                Titre("Photos échangées")
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
                    for (rang in photos.take(30).chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (m in rang) {
                            val b = image(m.image)
                            Box(
                                Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(Rayon.champ)).background(couleurs.envoye)
                                    .clickable(onClickLabel = "Agrandir") { n.aller(Ecran.PleinEcran(m.id)) },
                            ) { if (b != null) Image(b.asImageBitmap(), "Photo du ${jour(m.date)}", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        }
                        repeat(3 - rang.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (c.peutEcrire) {
                Titre("Mode d’envoi")
                Carte {
                    for (t in Transport.entries) {
                        if (t.ordinal > 0) Separation()
                        LigneChoix(t.libelle, t == c.transport) { app.agir { moteur.choisirTransport(numero, t) } }
                    }
                }
                Text(
                    "Essayez un mode de secours si vos messages restent « Non confirmés ». Les SMS de ces modes apparaissent aussi, illisibles, dans l’application SMS ${avec("de", qui)}.",
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), style = Style.petit, color = couleurs.secondaire,
                )
                BoutonLien("Trouver le meilleur mode", Modifier.padding(start = 8.dp), R.drawable.ic_gauge) { n.aller(Ecran.Performances) }
            }
        }
        if (messages > 0) {
            HorizontalDivider(color = couleurs.bordure)
            Row(
                Modifier.fillMaxWidth().background(couleurs.surface).clickable { supprimer = true }.navigationBarsPadding().heightIn(min = 56.dp).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icone(R.drawable.ic_trash_2, couleur = couleurs.erreur)
                Text("Supprimer la conversation", Modifier.padding(start = 12.dp), style = Style.fort, color = couleurs.erreur)
            }
        } else Spacer(Modifier.navigationBarsPadding())
    }
    if (supprimer && c != null) ConfirmerSuppression(c, { supprimer = false }) { n.accueil() }
}

// ---------------------------------------------------------------------- Vérification

@Composable
fun EcranVerification(n: Navigation, numero: String) {
    val app = application
    val contact by donnees(null, numero) { base.contact(numero) }
    val c = contact
    val code by produceState<List<String>?>(null, numero, c?.clePublique?.contentHashCode()) { value = app.codeVerification(numero) }
    Column(Modifier.fillMaxSize()) {
        Barre("Vérifier le contact", retour = n::retour)
        if (c == null) return@Column
        val qui = prenom(c.nom)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp)) {
            Text("Appelez $qui. Lisez ce code et comparez-le avec celui de l’autre téléphone.", style = Style.normal, color = couleurs.texte)
            val lu = code
            Column(
                Modifier.padding(top = 24.dp, bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(Rayon.bulle)).background(couleurs.surface).padding(horizontal = 8.dp, vertical = 24.dp)
                    .clearAndSetSemantics { contentDescription = lu?.let { "Code ${it.joinToString(", ")}" } ?: "Calcul du code" },
                Arrangement.spacedBy(16.dp),
            ) {
                if (lu == null) Text("Calcul du code en cours", Modifier.fillMaxWidth().padding(vertical = 23.dp), style = Style.normal, color = couleurs.secondaire, textAlign = TextAlign.Center)
                else for (l in lu.chunked(3)) Row { for (g in l) Text(g, Modifier.weight(1f), style = Style.chiffres, color = couleurs.texte, textAlign = TextAlign.Center) }
            }
            Text("Sur l’autre téléphone, le code est au même endroit, sur votre fiche.", style = Style.petit, color = couleurs.secondaire)
        }
        if (code != null && c.peutEcrire) Column(Modifier.navigationBarsPadding().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            BoutonPrincipal("Les codes sont identiques", Modifier.fillMaxWidth()) {
                app.agir { moteur.verifier(numero, true) }
                n.retour()
            }
            BoutonSecond("Les codes sont différents", Modifier.fillMaxWidth()) {
                app.agir { moteur.verifier(numero, false) }
                n.retour()
            }
        }
    }
}

// ---------------------------------------------------------------------- Photo en plein écran

@Composable
fun EcranPleinEcran(n: Navigation, idMessage: Long) = ThemeSewaChat(true) {
    val app = application
    val contexte = LocalContext.current
    val portee = rememberCoroutineScope()
    val message by donnees(null, idMessage) { base.message(idMessage) }
    val m = message
    val titre by donnees("", m?.numero) { m?.let { base.contact(it.numero)?.nom }.orEmpty() }
    val b = image(m?.image)
    var zoom by remember { mutableFloatStateOf(1f) }
    var place by remember { mutableStateOf(Offset.Zero) }

    fun enregistrer() {
        if (b != null) portee.launch {
            val ok = withContext(Dispatchers.IO) { app.photos.exporter(b) }
            Toast.makeText(contexte, if (ok) "Photo enregistrée dans la galerie" else "Photo non enregistrée. Vérifiez l’espace libre.", Toast.LENGTH_LONG).show()
        }
    }
    val demande = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) enregistrer() }

    Column(Modifier.fillMaxSize().background(couleurs.fond)) {
        Barre(titre, m?.let { "${jour(it.date)}, ${heure(it.date)}" }, n::retour, fermer = true)
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(Unit) {
                detectTransformGestures { _, glisse, z, _ ->
                    zoom = (zoom * z).coerceIn(1f, 5f)
                    val x = size.width * (zoom - 1) / 2
                    val y = size.height * (zoom - 1) / 2
                    place = Offset((place.x + glisse.x * zoom).coerceIn(-x, x), (place.y + glisse.y * zoom).coerceIn(-y, y))
                }
            },
            Alignment.Center,
        ) {
            if (b != null) Image(
                b.asImageBitmap(), if (m?.recu == true) "Photo reçue" else "Photo envoyée",
                Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = place.x, translationY = place.y), contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
            )
        }
        BoutonPrincipal("Enregistrer la photo", Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), R.drawable.ic_download, actif = b != null) {
            if (Build.VERSION.SDK_INT < 29 && contexte.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                demande.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else enregistrer()
        }
    }
}
