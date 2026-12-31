@file:OptIn(ExperimentalFoundationApi::class)

package sewachat.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import sewachat.app.R
import sewachat.app.Reseau
import sewachat.protocole.*
import sewachat.transport.ApplicationSms

private class Ligne(val contact: Contact, val dernier: Message?, val nonLus: Int)

@Composable
fun EcranConversations(n: Navigation) {
    val app = application
    var recherche by rememberSaveable { mutableStateOf("") }
    var aSupprimer by remember { mutableStateOf<Contact?>(null) }
    val lignes by donnees<List<Ligne>?>(null) {
        val derniers = base.derniersMessages().associateBy { it.numero }
        val nonLus = base.nonLus()
        base.contacts().filter { it.numero in derniers || it.cleChangee }
            .map { Ligne(it, derniers[it.numero], nonLus[it.numero] ?: 0) }
            .sortedByDescending { it.dernier?.date }
    }
    val trouves by donnees(emptyList<Message>(), recherche) { if (recherche.length < 2) emptyList() else base.chercher(recherche) }
    val reseau by app.pompe.reseau.collectAsStateWithLifecycle()
    var cherche by rememberSaveable { mutableStateOf(false) }
    fun fermer() {
        cherche = false
        recherche = ""
    }
    BackHandler(cherche) { fermer() }
    val liste = rememberLazyListState()
    // La recherche montre une autre liste : on la lit, et on la quitte, par le haut.
    LaunchedEffect(Unit) { snapshotFlow { cherche }.drop(1).collect { liste.scrollToItem(0) } }

    Column(Modifier.fillMaxSize()) {
        // Le haut reste noir quand la liste défile, pour l'heure et la batterie du téléphone.
        if (cherche) Entete { Recherche(recherche, { recherche = it }, ::fermer) } else Entete(trait = false) {}
        BoxWithConstraints(Modifier.weight(1f).navigationBarsPadding().imePadding()) {
            val toutes = lignes
            val u = minOf(maxWidth, 480.dp) / 390
            LazyColumn(Modifier.fillMaxSize(), liste, PaddingValues(bottom = 96.dp)) {
                // La place de l'en-tête, posé par-dessus la liste.
                if (!cherche) item(key = "entete") { Spacer(Modifier.height(u * HAUT)) }
                item(key = "reseau") { BandeauReseau(reseau) }
                if (!cherche) item(key = "defaut") { PropositionSms() }
                if (toutes == null) return@LazyColumn
                if (toutes.isEmpty()) item(key = "vide") {
                    Text(
                        "Aucune conversation. Touchez « Nouveau message » pour écrire.", Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
                        style = Style.normal, color = couleurs.secondaire, textAlign = TextAlign.Center,
                    )
                }
                item(key = "marge") { Spacer(Modifier.height(12.dp)) }
                val visibles = toutes.filter { recherche.isBlank() || it.contact.nom.contains(recherche, true) || it.contact.numero.contains(recherche) }
                items(visibles, key = { it.contact.numero }) { l ->
                    LigneConversation(l, { aSupprimer = l.contact }) { n.aller(Ecran.Conversation(l.contact.numero)) }
                }
                if (trouves.isNotEmpty()) {
                    item(key = "messages") { Titre("Messages") }
                    items(trouves, key = { "m${it.id}" }) { m ->
                        val c = toutes.firstOrNull { it.contact.numero == m.numero }?.contact ?: return@items
                        LigneConversation(Ligne(c, m, 0), null) { n.aller(Ecran.Conversation(m.numero)) }
                    }
                } else if (visibles.isEmpty() && recherche.isNotBlank()) item(key = "rien") {
                    Text("Aucun résultat pour « $recherche ».", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), style = Style.normal, color = couleurs.secondaire)
                }
            }
            if (!cherche) EnteteMessages(u, { if (liste.firstVisibleItemIndex == 0) liste.firstVisibleItemScrollOffset else Int.MAX_VALUE }, { cherche = true }) { n.aller(Ecran.Parametres) }
            if (!cherche) BoutonPrincipal("Nouveau message", Modifier.align(Alignment.BottomEnd).padding(16.dp), R.drawable.ic_square_pen) { n.aller(Ecran.NouveauMessage) }
        }
    }
    aSupprimer?.let { ConfirmerSuppression(it, { aSupprimer = null }) {} }
}

@Composable
private fun Recherche(texte: String, changer: (String) -> Unit, fermer: () -> Unit) {
    val cible = remember { FocusRequester() }
    LaunchedEffect(Unit) { cible.requestFocus() }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        BoutonIcone(R.drawable.ic_arrow_left, "Fermer la recherche", action = fermer)
        Champ(texte, "Contact ou message", Modifier.weight(1f).focusRequester(cible), R.drawable.ic_search, fond = Noir, changer = changer)
    }
}

/** Les mesures de l'en-tête viennent d'une maquette large de 390. */
private const val HAUT = 252
private const val HAUT_REDUIT = 72

/**
 * Le titre, avec l'aile du pigeon derrière les lettres et son corps devant.
 * Quand la liste défile, l'ensemble se réduit et reste en haut. [defile] : la distance parcourue, en pixels.
 */
@Composable
private fun EnteteMessages(u: Dp, defile: () -> Int, chercher: () -> Unit, reglages: () -> Unit) = CompositionLocalProvider(LocalCouleurs provides Sombre) {
    fun Density.reduction() = (defile() / (u * (HAUT - HAUT_REDUIT)).toPx()).coerceIn(0f, 1f)
    // Tout suit le doigt sans recomposer l'écran : seules la mise en place et l'image changent.
    Box(
        Modifier.fillMaxWidth().layout { mesurable, c ->
            val h = (u * (HAUT + (HAUT_REDUIT - HAUT) * reduction())).roundToPx()
            val p = mesurable.measure(c.copy(minHeight = h, maxHeight = h))
            layout(p.width, h) { p.place(0, 0) }
        }.background(Noir).clipToBounds(),
    ) {
        Box(
            Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).size(u * 390, u * HAUT).graphicsLayer {
                val r = reduction()
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = 1 + (HAUT_REDUIT.toFloat() / HAUT - 1) * r
                scaleY = scaleX
                // Le titre garde sa marge à gauche.
                translationX = (u * 20 * (1 - scaleX)).toPx()
            },
        ) {
            val oiseau = Modifier.padding(start = u * 81, top = u * 2).width(u * 295)
            Image(painterResource(R.drawable.pigeon), null, oiseau, alpha = 0.5f, contentScale = ContentScale.FillWidth)
            Text(
                "Messages", Modifier.padding(start = u * 20).paddingFromBaseline(top = u * 144).semantics { heading() },
                style = Style.geant.copy(fontSize = with(LocalDensity.current) { (u * 78).toSp() }, letterSpacing = (-0.02).em), color = Color.White, maxLines = 1, softWrap = false,
            )
            Image(painterResource(R.drawable.pigeon_corps), null, oiseau, contentScale = ContentScale.FillWidth)
        }
        Row(Modifier.align(Alignment.TopEnd).padding(end = 8.dp).offset { IntOffset(0, (u * 8 + (u * HAUT_REDUIT / 2 - 24.dp - u * 8) * reduction()).roundToPx()) }) {
            BoutonIcone(R.drawable.ic_settings, "Paramètres", action = reglages)
            BoutonIcone(R.drawable.ic_search, "Rechercher", action = chercher)
        }
        HorizontalDivider(Modifier.align(Alignment.BottomStart).graphicsLayer { alpha = reduction() }, color = couleurs.bordure)
    }
}

/** Ouvre le choix de l'application SMS du téléphone. [refuse] est appelé si SewaSMS n'est pas choisi. */
@Composable
fun choisirSewaSMS(refuse: () -> Unit): () -> Unit {
    val app = application
    val demande = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        app.synchroniser()
        if (!app.parDefaut.value) refuse()
    }
    return { runCatching { demande.launch(ApplicationSms.demande(app)) }.onFailure { refuse() } }
}

fun ouvrirApplicationsParDefaut(contexte: Context) {
    runCatching { contexte.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        .onFailure { contexte.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}

@Composable
private fun PropositionSms() {
    val app = application
    val contexte = LocalContext.current
    val parDefaut by app.parDefaut.collectAsStateWithLifecycle()
    var masquee by remember { mutableStateOf(System.currentTimeMillis() - app.reglages.propositionReportee < 7 * Moteur.JOUR) }
    var refus by rememberSaveable { mutableStateOf(false) }
    val choisir = choisirSewaSMS { refus = true }
    if (parDefaut || masquee) return
    Bandeau(
        R.drawable.ic_message_square,
        if (refus) "SewaSMS n’a pas été choisi. Vous pouvez le faire dans les réglages du téléphone, « Applications par défaut », puis « SMS »."
        else "Faites de SewaSMS l’application SMS de ce téléphone. Vos SMS actuels y seront repris. Seuls les MMS ne s’ouvrent pas.",
    ) {
        Row(Modifier.padding(start = 16.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            BoutonPrincipal(if (refus) "Ouvrir les réglages" else "Choisir SewaSMS") { if (refus) ouvrirApplicationsParDefaut(contexte) else choisir() }
            BoutonLien("Plus tard") {
                app.reglages.propositionReportee = System.currentTimeMillis()
                masquee = true
            }
        }
    }
}

@Composable
fun BandeauReseau(r: Reseau) = when (r) {
    Reseau.DISPONIBLE -> Unit
    Reseau.ABSENT -> Bandeau(R.drawable.ic_radio_off, "Pas de réseau. L’envoi reprendra tout seul.")
    Reseau.CARTE_A_CHOISIR -> Bandeau(R.drawable.ic_smartphone, "Choisissez la carte SIM des SMS dans les réglages du téléphone.")
}

@Composable
private fun LigneConversation(l: Ligne, supprimer: (() -> Unit)?, ouvrir: () -> Unit) {
    val c = couleurs
    val nouveau = l.nonLus > 0
    Row(
        Modifier.fillMaxWidth().combinedClickable(onLongClickLabel = "Supprimer la conversation", onLongClick = supprimer, onClick = ouvrir).padding(horizontal = 20.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(l.contact.numero)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(l.contact.nom, style = if (nouveau) Style.nom.copy(fontWeight = FontWeight.Bold) else Style.nom, color = c.texte, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.heightIn(min = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Resume(l) }
        }
        Column(Modifier.padding(start = 8.dp), Arrangement.spacedBy(3.dp), Alignment.End) {
            Text(l.dernier?.let { quand(it.date) }.orEmpty(), style = Style.petit, color = c.secondaire)
            if (nouveau) Box(
                Modifier.height(26.dp).defaultMinSize(minWidth = 28.dp).background(c.texte, CircleShape).padding(horizontal = 8.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "${l.nonLus} non lus" },
                contentAlignment = Alignment.Center,
            ) { Text("${l.nonLus}", style = Style.moyenFort, color = c.fond) } else Spacer(Modifier.height(26.dp))
        }
    }
}

@Composable
private fun RowScope.Resume(l: Ligne) {
    val c = couleurs
    val m = l.dernier
    val couleur = if (l.nonLus > 0) c.texte else c.secondaire
    val alerte = l.contact.cleChangee || l.contact.etat == EtatContact.SUSPENDU || m != null && (m.etat == EtatMessage.NON_ENVOYE || m.changement == Changement.MODIF_ECHEC)
    if (m != null && !alerte && !m.changement.supprime && m.genre == Genre.VOIX && m.recu) {
        val app = application
        val vocal by produceState(m.image?.let { app.vocaux.dejaLu(it) }, m.image) { value = m.image?.let { withContext(Dispatchers.IO) { app.vocaux.lire(it) } } }
        Ondes(vocal?.niveaux?.chunked(2) { it.max() } ?: List(14) { 0f }, Modifier.width(84.dp).height(20.dp).semantics { contentDescription = "Message vocal" }, couleur)
        Text(minutes(m.duree), style = Style.moyen, color = couleur)
        return
    }
    when {
        alerte -> Icone(R.drawable.ic_circle_alert, 18.dp, c.erreur)
        m == null || m.changement.supprime -> Unit
        m.genre == Genre.IMAGE -> Icone(R.drawable.ic_image, 20.dp, couleur)
        m.genre == Genre.VOIX -> Icone(R.drawable.ic_mic, 20.dp, couleur)
        m.etat == EtatMessage.RECU -> Icone(R.drawable.ic_check_check, 18.dp, couleur, "Reçu")
        m.etat == EtatMessage.ENVOYE || m.etat == EtatMessage.NON_CONFIRME || m.etat == EtatMessage.EN_COURS || m.etat == EtatMessage.RELAYE -> Icone(R.drawable.ic_check, 18.dp, couleur, "Envoyé")
        m.etat == EtatMessage.ATTENTE || m.etat == EtatMessage.CONFIE -> Icone(R.drawable.ic_clock, 18.dp, couleur, "En cours d’envoi")
    }
    val texte = when {
        l.contact.cleChangee -> "A changé de téléphone"
        l.contact.etat == EtatContact.SUSPENDU -> "Envoi suspendu"
        m == null -> ""
        m.changement == Changement.MODIF_ECHEC -> "Modification non envoyée"
        m.changement.supprime -> "Message supprimé"
        m.etat == EtatMessage.NON_ENVOYE -> "Message non envoyé"
        m.etat == EtatMessage.ILLISIBLE -> "Message illisible"
        m.genre == Genre.TEXTE -> m.texte.replace('\n', ' ')
        m.genre == Genre.VOIX -> "Vous : voix, ${minutes(m.duree)}"
        m.recu -> "Photo"
        else -> "Vous : photo"
    }
    Text(texte, Modifier.weight(1f), style = Style.moyen, color = couleur, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
