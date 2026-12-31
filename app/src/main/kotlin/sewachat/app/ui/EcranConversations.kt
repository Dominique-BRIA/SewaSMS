@file:OptIn(ExperimentalFoundationApi::class)

package sewachat.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

    Column(Modifier.fillMaxSize()) {
        Barre("SewaChat", retour = null) { BoutonIcone(R.drawable.ic_settings, "Paramètres") { n.aller(Ecran.Parametres) } }
        BandeauReseau(reseau)
        Box(Modifier.weight(1f).navigationBarsPadding().imePadding()) {
            val toutes = lignes
            if (toutes != null && toutes.isEmpty()) Vide(R.drawable.ic_message_square, "Aucune conversation. Touchez « Nouveau message » pour écrire.")
            else if (toutes != null) LazyColumn(contentPadding = PaddingValues(bottom = 80.dp)) {
                item(key = "recherche") {
                    Champ(recherche, "Rechercher un contact ou un message", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), R.drawable.ic_search) { recherche = it }
                }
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
                } else if (visibles.isEmpty()) item(key = "rien") {
                    Text("Aucun résultat pour « $recherche ».", Modifier.padding(16.dp), style = Style.normal, color = couleurs.secondaire)
                }
            }
            BoutonPrincipal("Nouveau message", Modifier.align(Alignment.BottomEnd).padding(16.dp), R.drawable.ic_square_pen) { n.aller(Ecran.NouveauMessage) }
        }
    }
    aSupprimer?.let { ConfirmerSuppression(it, { aSupprimer = null }) {} }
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
    Row(Modifier.fillMaxWidth().combinedClickable(onLongClickLabel = "Supprimer la conversation", onLongClick = supprimer, onClick = ouvrir).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(l.contact.nom)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(l.contact.nom, Modifier.weight(1f), style = Style.fort, color = c.texte, maxLines = 1, overflow = TextOverflow.Ellipsis)
                l.dernier?.let { Text(quand(it.date), Modifier.padding(start = 8.dp), style = Style.petit, color = c.secondaire) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) { Resume(l) }
                if (l.nonLus > 0) Box(
                    Modifier.padding(start = 8.dp).defaultMinSize(20.dp, 20.dp).background(c.texte, CircleShape).padding(horizontal = 6.dp)
                        .semantics(mergeDescendants = true) { contentDescription = "${l.nonLus} non lus" },
                    contentAlignment = Alignment.Center,
                ) { Text("${l.nonLus}", style = Style.petit.copy(fontWeight = Style.fort.fontWeight), color = c.fond) }
            }
        }
    }
}

@Composable
private fun Resume(l: Ligne) {
    val c = couleurs
    val m = l.dernier
    val couleur = if (l.nonLus > 0) c.texte else c.secondaire
    when {
        l.contact.cleChangee || l.contact.etat == EtatContact.SUSPENDU -> Icone(R.drawable.ic_circle_alert, 16.dp, c.erreur)
        m == null || m.changement.supprime -> Unit
        m.etat == EtatMessage.NON_ENVOYE || m.changement == Changement.MODIF_ECHEC -> Icone(R.drawable.ic_circle_alert, 16.dp, c.erreur)
        m.etat == EtatMessage.RECU -> Icone(R.drawable.ic_check_check, 16.dp, couleur, "Reçu")
        m.etat == EtatMessage.ENVOYE || m.etat == EtatMessage.NON_CONFIRME || m.etat == EtatMessage.EN_COURS -> Icone(R.drawable.ic_check, 16.dp, couleur, "Envoyé")
        m.etat == EtatMessage.ATTENTE -> Icone(R.drawable.ic_clock, 16.dp, couleur, "En cours d’envoi")
        m.genre == Genre.IMAGE -> Icone(R.drawable.ic_image, 16.dp, couleur)
        m.genre == Genre.VOIX -> Icone(R.drawable.ic_mic, 16.dp, couleur)
    }
    val texte = when {
        l.contact.cleChangee -> "A changé de téléphone"
        l.contact.etat == EtatContact.SUSPENDU -> "Envoi suspendu"
        m == null -> ""
        m.changement == Changement.MODIF_ECHEC -> "Modification non envoyée"
        m.changement.supprime -> "Message supprimé"
        m.etat == EtatMessage.NON_ENVOYE -> "Message non envoyé"
        m.genre == Genre.TEXTE -> m.texte.replace('\n', ' ')
        m.genre == Genre.VOIX -> "Message vocal, ${minutes(m.duree)}"
        m.recu && m.mode == Mode.APERCU -> "Photo reçue en aperçu"
        m.recu -> "Photo reçue"
        else -> "Photo"
    }
    Text(texte, style = if (l.nonLus > 0) Style.moyenFort else Style.moyen, color = couleur, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
