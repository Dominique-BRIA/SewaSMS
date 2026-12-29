package sewachat.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import sewachat.app.R
import sewachat.app.Repertoire
import sewachat.app.agir
import sewachat.protocole.*

private class Fil(val contact: Contact?, val messages: List<Message>, val transferts: List<Transfert>)

@Composable
fun EcranConversation(n: Navigation, numero: String) {
    val app = application
    val fil by donnees<Fil?>(null, numero) {
        Fil(base.contact(numero), base.messages(numero), base.transfertsActifs().filter { it.numero == numero })
    }
    val reseau by app.pompe.reseau.collectAsStateWithLifecycle()
    var texte by rememberSaveable(numero) { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var supprimer by remember { mutableStateOf(false) }

    // Ouverte et visible : ses messages sont lus et ne sont plus notifiés.
    var visible by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { visible = true }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { visible = false }
    DisposableEffect(numero, visible) {
        app.notifications.visible = numero.takeIf { visible }
        onDispose { app.notifications.visible = null }
    }
    val dernier = fil?.messages?.lastOrNull()?.id
    LaunchedEffect(numero, dernier, visible) {
        if (visible) {
            app.notifications.effacer(numero)
            app.agir { moteur.marquerLus(numero) }
        }
    }

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { n.aller(Ecran.EnvoiPhoto(numero, it)) } }
    val f = fil ?: return
    val c = f.contact ?: return Column(Modifier.fillMaxSize()) {
        Barre("Conversation", retour = n::retour)
        Vide(R.drawable.ic_message_square, "Cette conversation n’existe plus.")
    }
    // L'absence de réponse dépend de l'heure : l'écran la vérifie tant qu'il attend.
    var tour by remember { mutableIntStateOf(0) }
    if (c.etat == EtatContact.ATTENTE) LaunchedEffect(numero) {
        while (true) {
            delay(10_000)
            tour++
        }
    }
    val sansReponse = remember(tour, c) { app.moteur.sansReponse(c) }

    Column(Modifier.fillMaxSize()) {
        Barre(c.nom, Repertoire.afficher(numero).takeIf { it != c.nom }, n::retour, avatar = c.nom, surTitre = { n.aller(Ecran.Fiche(numero)) }) {
            Box {
                BoutonIcone(R.drawable.ic_ellipsis_vertical, "Plus d’options") { menu = true }
                DropdownMenu(menu, { menu = false }, containerColor = couleurs.surface) {
                    DropdownMenuItem({ Text("Voir le contact", style = Style.normal) }, {
                        menu = false
                        n.aller(Ecran.Fiche(numero))
                    })
                    if (f.messages.isNotEmpty()) DropdownMenuItem({ Text("Supprimer la conversation", style = Style.normal, color = couleurs.erreur) }, {
                        menu = false
                        supprimer = true
                    })
                }
            }
        }
        BandeauReseau(reseau)
        BandeauContact(c, sansReponse)
        val liste = rememberLazyListState()
        LaunchedEffect(dernier) { liste.scrollToItem(0) }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), liste, PaddingValues(horizontal = 16.dp, vertical = 12.dp), reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        ) {
            // Une photo en cours d'arrivée, sauf si c'est la version nette d'un aperçu déjà affiché.
            val nette = f.messages.lastOrNull { it.nette == EtatNette.DEMANDEE }
            val entrants = f.transferts.filter { !it.sortant && it.type == TypeTrame.IMG && it.recus > 0 }
            val pourNette = entrants.lastOrNull { nette != null && it.k == nette.modeMax?.k }
            items(entrants.filter { it.id != pourNette?.id }.reversed(), key = { "t${it.id}" }) { t ->
                Bulle(true) {
                    Text("Photo en cours de réception", style = Style.normal, color = couleurs.texte)
                    Avancement(minOf(t.recus, t.k), t.k)
                }
            }
            items(f.messages.indices.reversed().toList(), key = { f.messages[it].id }) { i ->
                val m = f.messages[i]
                Column(Modifier.fillMaxWidth()) {
                    if (i == 0 || jour(f.messages[i - 1].date) != jour(m.date)) Text(
                        jour(m.date), Modifier.fillMaxWidth().padding(bottom = 8.dp), style = Style.petit, color = couleurs.secondaire, textAlign = TextAlign.Center,
                    )
                    BulleMessage(n, c, m, f.transferts.lastOrNull { it.idMessage == m.id }, pourNette.takeIf { nette?.id == m.id })
                }
            }
        }
        if (c.peutComposer) Saisie(
            texte, { texte = it }, if (texte.isBlank()) 0 else remember(texte, c, sansReponse) { app.moteur.nbSmsTexte(c, texte.trim()) },
            { photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        ) {
            val t = texte.trim()
            texte = ""
            app.agir { moteur.envoyerTexte(numero, t) }
        } else Spacer(Modifier.navigationBarsPadding())
    }
    if (supprimer) ConfirmerSuppression(c, { supprimer = false }) { n.accueil() }
}

@Composable
fun ConfirmerSuppression(c: Contact, fermer: () -> Unit, apres: () -> Unit) {
    val app = application
    Confirmation(
        "Supprimer la conversation", "Les messages et les photos échangés avec ${prenom(c.nom)} seront effacés de ce téléphone.", "Supprimer", "Garder", fermer,
    ) {
        app.agir { moteur.supprimerConversation(c.numero) }
        apres()
    }
}

/** Ce qu'il faut savoir ou régler avec ce contact. */
@Composable
private fun BandeauContact(c: Contact, sansReponse: Boolean) {
    val app = application
    val qui = prenom(c.nom)
    val relier: () -> Unit = { app.agir { moteur.relier(c.numero) } }
    when {
        c.cleChangee -> Bandeau(R.drawable.ic_circle_alert, "$qui a changé de téléphone ou réinstallé SewaChat. En cas de doute, appelez avant de continuer.") { BoutonBandeau("Continuer, 1 SMS", relier) }
        c.etat == EtatContact.SUSPENDU -> Bandeau(
            R.drawable.ic_circle_alert, "Les codes étaient différents. Vos messages pourraient être lus par quelqu’un d’autre.",
        ) { BoutonBandeau("Recommencer, 1 SMS", relier) }
        c.etat == EtatContact.NOUVEAU -> Bandeau(R.drawable.ic_smartphone, "Le premier message coûte 1 SMS de plus, 3 au maximum, pour relier vos téléphones.")
        c.etat == EtatContact.ATTENTE && c.dateCle < 0 -> Bandeau(R.drawable.ic_circle_alert, "Le SMS n’est pas parti. Vérifiez votre crédit.") { BoutonBandeau("Réessayer, 1 SMS", relier) }
        sansReponse -> Bandeau(R.drawable.ic_circle_alert, "$qui n’a pas répondu. Vérifiez que son téléphone est allumé et que SewaChat y est installé.") {
            BoutonBandeau("Réessayer, 1 SMS", relier)
        }
        c.etat == EtatContact.ATTENTE -> Bandeau(R.drawable.ic_clock, "Vos messages partiront dès que le téléphone ${avec("de", qui)} aura répondu.")
    }
}

@Composable
private fun BoutonBandeau(texte: String, action: () -> Unit) = BoutonPrincipal(texte, Modifier.padding(start = 16.dp, bottom = 12.dp), action = action)

@Composable
private fun Saisie(texte: String, changer: (String) -> Unit, nb: Int, photo: () -> Unit, envoyer: () -> Unit) {
    Column(Modifier.background(couleurs.surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(couleurs.bordure))
        Row(Modifier.navigationBarsPadding().imePadding().padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
            BoutonIcone(R.drawable.ic_image, "Joindre une photo", action = photo)
            Champ(texte, "Message", Modifier.weight(1f).padding(horizontal = 4.dp), lignes = 5, clavier = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)) {
                if (it.toByteArray().size <= 2000) changer(it)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BoutonIcone(R.drawable.ic_send_horizontal, "Envoyer", actif = nb > 0, plein = nb > 0, action = envoyer)
                if (nb > 0) Text(sms(nb), style = Style.petit, color = couleurs.secondaire)
            }
        }
    }
}

@Composable
private fun Bulle(recu: Boolean, image: Boolean = false, contenu: @Composable ColumnScope.() -> Unit) {
    val c = couleurs
    val forme = RoundedCornerShape(Rayon.bulle)
    Box(Modifier.fillMaxWidth(), if (recu) Alignment.CenterStart else Alignment.CenterEnd) {
        Column(
            (if (image) Modifier.width(264.dp) else Modifier.widthIn(max = 280.dp)).clip(forme)
                .then(if (recu) Modifier.background(c.surface).border(1.dp, c.bordure, forme) else Modifier.background(c.envoye))
                .padding(if (image) PaddingValues(4.dp) else PaddingValues(horizontal = 12.dp, vertical = 8.dp)),
            content = contenu,
        )
    }
}

@Composable
private fun BulleMessage(n: Navigation, c: Contact, m: Message, envoi: Transfert?, arrivee: Transfert?) {
    val app = application
    val reseauDisponible = app.pompe.reseau.collectAsStateWithLifecycle().value == sewachat.app.Reseau.DISPONIBLE
    Bulle(m.recu, m.genre == Genre.IMAGE) {
        val marge = if (m.genre == Genre.IMAGE) Modifier.padding(horizontal = 8.dp) else Modifier
        if (m.genre == Genre.TEXTE) Text(m.texte, style = Style.normal, color = couleurs.texte)
        else {
            Vignette(m) { n.aller(Ecran.PleinEcran(m.id)) }
            if (m.recu) VersionNette(c, m, arrivee)
        }
        if (!m.recu && envoi != null && envoi.etat == EtatTransfert.A_PREPARER) Text("Préparation de la version nette", marge.padding(top = 8.dp), style = Style.moyen, color = couleurs.texte)
        // Un texte d'un seul SMS n'a pas besoin de barre.
        if (!m.recu && envoi != null && envoi.etat == EtatTransfert.ENVOI && envoi.objectif > 1) {
            Row(marge.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (envoi.reponse) "Version nette, " else "") + "${envoi.prochain} SMS sur ${envoi.objectif}", Modifier.weight(1f), style = Style.moyen, color = couleurs.texte,
                )
                BoutonLien("Annuler") { app.agir { moteur.annuler(m.id) } }
            }
            Barre(envoi.prochain, envoi.objectif, marge)
            Text("Encore ${dureeEnvoi(envoi.objectif - envoi.prochain)}", marge.padding(top = 4.dp), style = Style.petit, color = couleurs.secondaire)
        }
        Row(marge.align(Alignment.End).padding(top = 4.dp, bottom = if (m.genre == Genre.IMAGE) 4.dp else 0.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(heure(m.date), style = Style.petit, color = couleurs.secondaire)
            if (!m.recu) EtatEnvoi(m)
        }
        if (!m.recu && c.peutComposer && (m.etat == EtatMessage.NON_CONFIRME || m.etat == EtatMessage.NON_ENVOYE))
            BoutonLien("Renvoyer", icone = R.drawable.ic_refresh_cw) { app.agir { moteur.renvoyer(m.id) } }
        if (!m.recu && m.etat == EtatMessage.ATTENTE && (envoi == null || envoi.objectif == 1 && !reseauDisponible)) BoutonLien("Annuler") { app.agir { moteur.annuler(m.id) } }
        if (m.etat == EtatMessage.NON_ENVOYE) Text("Vérifiez votre crédit SMS.", marge, style = Style.petit, color = couleurs.secondaire)
    }
}

@Composable
private fun EtatEnvoi(m: Message) {
    val c = couleurs
    val absent = application.pompe.reseau.collectAsStateWithLifecycle().value != sewachat.app.Reseau.DISPONIBLE
    when (m.etat) {
        EtatMessage.ATTENTE -> Etat(R.drawable.ic_clock, if (absent) "En attente du réseau" else "En attente")
        EtatMessage.EN_COURS -> Etat(R.drawable.ic_clock, "Envoi")
        EtatMessage.RECU -> Etat(R.drawable.ic_check_check, "Reçu")
        EtatMessage.NON_CONFIRME -> Etat(R.drawable.ic_circle_alert, "Non confirmé", c.erreur)
        EtatMessage.NON_ENVOYE -> Etat(R.drawable.ic_circle_alert, "Non envoyé", c.erreur)
        EtatMessage.ANNULE -> Etat(R.drawable.ic_x, "Annulé")
        EtatMessage.ARRIVE -> Unit
    }
}

@Composable
private fun Etat(@DrawableRes icone: Int, texte: String, couleur: androidx.compose.ui.graphics.Color = couleurs.secondaire) =
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icone(icone, 16.dp, couleur)
        Text(texte, style = Style.petit, color = couleur)
    }

@Composable
private fun VersionNette(c: Contact, m: Message, arrivee: Transfert?) {
    val app = application
    val mode = m.modeMax
    val note = Modifier.padding(horizontal = 8.dp)
    when {
        m.nette == EtatNette.OBTENUE || m.mode != Mode.APERCU -> Unit
        m.nette == EtatNette.INDISPONIBLE -> Text("La version nette n’est plus disponible.", note.padding(top = 8.dp), style = Style.petit, color = couleurs.secondaire)
        mode == null || !c.peutEcrire -> Unit
        arrivee != null -> Column(note.padding(top = 8.dp)) {
            Text("Version nette en cours de réception", style = Style.moyen, color = couleurs.texte)
            Avancement(minOf(arrivee.recus, arrivee.k), arrivee.k)
        }
        m.nette == EtatNette.DEMANDEE -> {
            Text("Version nette demandée ${if (jour(m.dateDemande) == "Aujourd’hui") "à ${heure(m.dateDemande)}" else jour(m.dateDemande).lowercase()}", note.padding(top = 8.dp), style = Style.petit, color = couleurs.secondaire)
            if (System.currentTimeMillis() - m.dateDemande > 3 * Moteur.MINUTE) BoutonLien("Redemander, 1 SMS", icone = R.drawable.ic_refresh_cw) { app.agir { moteur.demanderNette(m.id) } }
        }
        System.currentTimeMillis() - m.date > 7 * Moteur.JOUR -> Unit
        else -> {
            BoutonLien("Demander la version nette", icone = R.drawable.ic_download) { app.agir { moteur.demanderNette(m.id) } }
            Text("${sms(app.moteur.nbSmsImage(c, mode))} pour ${prenom(c.nom)}, 1 pour vous", note, style = Style.petit, color = couleurs.secondaire)
        }
    }
}

@Composable
private fun Avancement(fait: Int, total: Int) {
    Text("$fait SMS sur $total", Modifier.padding(vertical = 4.dp), style = Style.petit, color = couleurs.secondaire)
    Barre(fait, total)
}

@Composable
fun Barre(fait: Int, total: Int, modifier: Modifier = Modifier) = LinearProgressIndicator(
    { fait.toFloat() / total }, modifier.fillMaxWidth().height(4.dp), color = couleurs.actionTexte, trackColor = couleurs.bordure, strokeCap = StrokeCap.Round, gapSize = 0.dp,
    drawStopIndicator = {},
)

/** L'image décodée, lue hors du fil d'affichage la première fois. */
@Composable
fun image(nom: String?): Bitmap? {
    val app = application
    return produceState(nom?.let { app.photos.dejaLue(it) }, nom) { value = nom?.let { withContext(Dispatchers.IO) { app.photos.lire(it) } } }.value
}

@Composable
private fun Vignette(m: Message, ouvrir: () -> Unit) {
    val b = image(m.image)
    val forme = RoundedCornerShape(Rayon.champ)
    Box(Modifier.fillMaxWidth().aspectRatio(if (b == null) 1.5f else (b.width.toFloat() / b.height).coerceIn(0.8f, 1.9f)).clip(forme).background(couleurs.envoye).clickable(onClickLabel = "Agrandir", onClick = ouvrir)) {
        if (b != null) Image(b.asImageBitmap(), if (m.recu) "Photo reçue" else "Photo envoyée", Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
        if (m.recu && m.mode == Mode.APERCU) Text(
            "Aperçu", Modifier.padding(8.dp).background(couleurs.surface, forme).padding(horizontal = 8.dp, vertical = 2.dp),
            style = Style.petit.copy(fontWeight = Style.fort.fontWeight), color = couleurs.texte,
        )
    }
}
