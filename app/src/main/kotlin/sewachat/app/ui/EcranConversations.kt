@file:OptIn(ExperimentalFoundationApi::class)

package sewachat.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sewachat.app.R
import sewachat.app.Reseau
import sewachat.protocole.*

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

    Column(Modifier.fillMaxSize()) {
        // Le haut reste noir quand la liste défile, pour l'heure et la batterie du téléphone.
        if (cherche) Entete { Recherche(recherche, { recherche = it }, ::fermer) } else Entete(trait = false) {}
        Box(Modifier.weight(1f).navigationBarsPadding().imePadding()) {
            val toutes = lignes
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                if (!cherche) item(key = "entete") { EnteteMessages({ cherche = true }) { n.aller(Ecran.Parametres) } }
                item(key = "reseau") { BandeauReseau(reseau) }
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

/** Le titre, avec l'aile du pigeon derrière les lettres et son corps devant. */
@Composable
private fun EnteteMessages(chercher: () -> Unit, reglages: () -> Unit) = CompositionLocalProvider(LocalCouleurs provides Sombre) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(Noir)) {
        // Les mesures viennent d'une maquette large de 390.
        val u = minOf(maxWidth, 480.dp) / 390
        Box(Modifier.width(u * 390).height(u * 252)) {
            val oiseau = Modifier.padding(start = u * 81, top = u * 2).width(u * 295)
            Image(painterResource(R.drawable.pigeon), null, oiseau, alpha = 0.5f, contentScale = ContentScale.FillWidth)
            Text(
                "Messages", Modifier.padding(start = u * 20).paddingFromBaseline(top = u * 144).semantics { heading() },
                style = Style.geant.copy(fontSize = with(LocalDensity.current) { (u * 78).toSp() }, letterSpacing = (-0.02).em), color = Color.White, maxLines = 1, softWrap = false,
            )
            Image(painterResource(R.drawable.pigeon_corps), null, oiseau, contentScale = ContentScale.FillWidth)
        }
        Row(Modifier.align(Alignment.TopEnd).padding(top = u * 8, end = 8.dp)) {
            BoutonIcone(R.drawable.ic_settings, "Paramètres", action = reglages)
            BoutonIcone(R.drawable.ic_search, "Rechercher", action = chercher)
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
        m.etat == EtatMessage.ENVOYE || m.etat == EtatMessage.NON_CONFIRME || m.etat == EtatMessage.EN_COURS -> Icone(R.drawable.ic_check, 18.dp, couleur, "Envoyé")
        m.etat == EtatMessage.ATTENTE -> Icone(R.drawable.ic_clock, 18.dp, couleur, "En cours d’envoi")
    }
    val texte = when {
        l.contact.cleChangee -> "A changé de téléphone"
        l.contact.etat == EtatContact.SUSPENDU -> "Envoi suspendu"
        m == null -> ""
        m.changement == Changement.MODIF_ECHEC -> "Modification non envoyée"
        m.changement.supprime -> "Message supprimé"
        m.etat == EtatMessage.NON_ENVOYE -> "Message non envoyé"
        m.genre == Genre.TEXTE -> m.texte.replace('\n', ' ')
        m.genre == Genre.VOIX -> "Vous : voix, ${minutes(m.duree)}"
        m.recu -> "Photo"
        else -> "Vous : photo"
    }
    Text(texte, Modifier.weight(1f), style = Style.moyen, color = couleur, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
