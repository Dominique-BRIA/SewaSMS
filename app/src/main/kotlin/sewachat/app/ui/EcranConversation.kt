@file:OptIn(ExperimentalFoundationApi::class)

package sewachat.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sewachat.app.Dictee
import sewachat.app.R
import sewachat.app.Repertoire
import sewachat.app.agir
import sewachat.protocole.*

private class Fil(val contact: Contact?, val messages: List<Message>, val transferts: List<Transfert>)

@Composable
fun EcranConversation(n: Navigation, numero: String, prerempli: String = "") {
    val app = application
    val fil by donnees<Fil?>(null, numero) {
        Fil(base.contact(numero), base.messages(numero), base.transfertsActifs().filter { it.numero == numero })
    }
    val reseau by app.pompe.reseau.collectAsStateWithLifecycle()
    var texte by rememberSaveable(numero, prerempli) { mutableStateOf(prerempli) }
    var menu by remember { mutableStateOf(false) }
    var supprimer by remember { mutableStateOf(false) }
    var aEffacer by remember { mutableStateOf<Message?>(null) }
    // Le message en cours de modification, et le brouillon mis de côté pendant ce temps.
    var corrige by rememberSaveable(numero) { mutableStateOf<Long?>(null) }
    var brouillon by rememberSaveable(numero) { mutableStateOf("") }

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

    SuivreVoix(numero)
    val dictee = app.dictee.etat.collectAsStateWithLifecycle().value?.takeIf { it.numero == numero }
    val avis by app.dictee.avis.collectAsStateWithLifecycle()
    var microRefuse by remember { mutableStateOf(false) }
    var avertirVoix by remember { mutableStateOf<ByteArray?>(null) }
    val micro = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { microRefuse = !it }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { n.aller(Ecran.EnvoiPhoto(numero, it)) } }
    val f = fil ?: return
    val c = f.contact ?: return Column(Modifier.fillMaxSize()) {
        Barre("Conversation", retour = n::retour)
        Vide(R.drawable.ic_message_square, "Cette conversation n’existe plus.")
    }

    Column(Modifier.fillMaxSize()) {
        Barre(c.nom, Repertoire.afficher(numero).takeIf { it != c.nom }, n::retour, avatar = c.nom, surTitre = { n.aller(Ecran.Fiche(numero)) }) {
            Box {
                BoutonIcone(R.drawable.ic_ellipsis_vertical, "Plus d’options") { menu = true }
                DropdownMenu(menu, { menu = false }, containerColor = couleurs.surface) {
                    DropdownMenuItem({ Text("Voir le contact", style = Style.normal) }, {
                        menu = false
                        n.aller(Ecran.Fiche(numero))
                    })
                    if (c.telephone) DropdownMenuItem({ Text("Signaler", style = Style.normal) }, {
                        menu = false
                        n.aller(Ecran.Signaler(numero))
                    })
                    DropdownMenuItem({ Text(if (c.bloque) "Débloquer" else "Bloquer", style = Style.normal) }, {
                        menu = false
                        app.agir { moteur.bloquer(numero, !c.bloque) }
                    })
                    if (f.messages.isNotEmpty()) DropdownMenuItem({ Text("Supprimer la conversation", style = Style.normal, color = couleurs.erreur) }, {
                        menu = false
                        supprimer = true
                    })
                }
            }
        }
        BandeauReseau(reseau)
        BandeauContact(c)
        val avisEntraide by app.entraide.avis.collectAsStateWithLifecycle()
        avisEntraide?.takeIf { it.numero == numero }?.let { a ->
            Bandeau(R.drawable.ic_circle_alert, a.texte) { BoutonLien("Fermer", Modifier.padding(start = 36.dp)) { app.entraide.avis.value = null } }
        }
        val liste = rememberLazyListState()
        LaunchedEffect(dernier) { liste.scrollToItem(0) }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), liste, PaddingValues(horizontal = 16.dp, vertical = 12.dp), reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
        ) {
            // Une photo en cours d'arrivée, sauf si c'est la version nette d'un aperçu déjà affiché.
            val nette = f.messages.lastOrNull { it.nette == EtatNette.DEMANDEE }
            val entrants = f.transferts.filter { !it.sortant && (it.type == TypeTrame.IMG || it.type == TypeTrame.IMG_CLAIR || it.type.vocal) && it.recus > 0 }
            val pourNette = entrants.lastOrNull { nette != null && !it.type.vocal && it.k == nette.modeMax?.k }
            items(entrants.filter { it.id != pourNette?.id }.reversed(), key = { "t${it.id}" }) { t ->
                Bulle(true) {
                    Text(if (t.type.vocal) "Message vocal en cours de réception" else "Photo en cours de réception", style = Style.normal, color = couleurs.texte)
                    Avancement(minOf(t.recus, t.k), t.k)
                }
            }
            items(f.messages.indices.reversed().toList(), key = { f.messages[it].id }) { i ->
                val m = f.messages[i]
                Column(Modifier.fillMaxWidth()) {
                    if (i == 0 || jour(f.messages[i - 1].date) != jour(m.date)) Text(
                        jour(m.date), Modifier.fillMaxWidth().padding(bottom = 8.dp), style = Style.petit, color = couleurs.secondaire, textAlign = TextAlign.Center,
                    )
                    BulleMessage(n, c, m, f.transferts.lastOrNull { it.idMessage == m.id }, pourNette.takeIf { nette?.id == m.id }, {
                        if (corrige == null) brouillon = texte
                        corrige = m.id
                        texte = m.texte
                    }) { aEffacer = m }
                }
            }
        }
        val aCorriger = corrige?.let { id -> f.messages.firstOrNull { it.id == id } }?.takeIf { app.moteur.peutCorriger(c, it) }
        fun finir() {
            corrige = null
            texte = brouillon
            brouillon = ""
        }
        val nb = when {
            texte.isBlank() || aCorriger != null && texte.trim() == aCorriger.texte -> 0
            else -> remember(texte, c, aCorriger) { if (aCorriger != null) app.moteur.nbSmsCorrection(c, aCorriger, texte.trim()) else app.moteur.nbSmsTexte(c, texte.trim()) }
        }
        fun envoyerVoix(octets: ByteArray) {
            app.dictee.abandonner()
            app.agir { moteur.envoyerVoix(numero, octets) }
        }
        if (c.peutComposer) Saisie(
            texte, { texte = it }, nb, aCorriger != null, c, dictee,
            {
                microRefuse = false
                if (!app.enregistreur.autorise) micro.launch(android.Manifest.permission.RECORD_AUDIO) else app.dictee.commencer(numero)
                app.dictee.etat.value?.etape == Dictee.Etape.MICRO
            },
            {
                val prets = dictee?.octets
                if (prets != null) { if (c.peutEcrire) envoyerVoix(prets) else avertirVoix = prets }
                else app.dictee.terminer { if (c.peutEcrire) envoyerVoix(it) else avertirVoix = it }
            },
            { photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            {
                if (aCorriger != null) EnteteModification(
                    if (app.moteur.parCorrection(c, aCorriger)) "${prenom(c.nom)} recevra un nouveau SMS qui commence par « Correction : »." else "Le nouveau texte remplacera l’ancien.", ::finir,
                )
                else if (microRefuse) AvisVoix("SewaSMS n’a pas accès au micro. Autorisez-le pour enregistrer un message vocal.", true) { microRefuse = false }
                else avis?.let { AvisVoix(it, false) { app.dictee.avis.value = null } }
            },
        ) {
            val t = texte.trim()
            if (aCorriger != null) {
                finir()
                app.agir { moteur.corriger(aCorriger.id, t) }
            } else {
                texte = ""
                app.agir { moteur.envoyerTexte(numero, t) }
            }
        } else Text(
            if (c.etat == EtatContact.SUSPENDU) "" else "Vous ne pouvez pas répondre à cet expéditeur.",
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), style = Style.moyen, color = couleurs.secondaire, textAlign = TextAlign.Center,
        )
    }
    avertirVoix?.let { octets ->
        Confirmation(
            "Envoyer le message vocal", "${prenom(c.nom)} ne pourra l’écouter que si SewaSMS est installé sur son téléphone. Sinon, des SMS illisibles s’afficheront. Il part sans chiffrement.",
            "Envoyer quand même, ${sms(app.moteur.nbSmsVoix(c, octets.size))}", "Annuler", { avertirVoix = null }, efface = false,
        ) {
            app.dictee.abandonner()
            app.agir { moteur.envoyerVoix(numero, octets) }
        }
    }
    aEffacer?.let { m -> SupprimerMessage(c, m) { aEffacer = null } }
    if (supprimer) ConfirmerSuppression(c, { supprimer = false }) { n.accueil() }
}

@Composable
fun ConfirmerSuppression(c: Contact, fermer: () -> Unit, apres: () -> Unit) {
    val app = application
    Confirmation(
        "Supprimer la conversation", "Tous les messages échangés avec ${prenom(c.nom)} seront effacés de ce téléphone, photos et voix comprises.", "Supprimer", "Garder", fermer,
    ) {
        app.agir { supprimerConversation(c.numero) }
        apres()
    }
}

/** Ce qu'il faut savoir ou régler avec ce contact. */
@Composable
private fun BandeauContact(c: Contact) {
    val app = application
    val qui = prenom(c.nom)
    var detail by remember { mutableStateOf(false) }
    val relier: () -> Unit = { app.agir { moteur.relier(c.numero) } }
    when {
        c.bloque -> Bandeau(R.drawable.ic_circle_alert, "Contact bloqué. Ses messages n’arrivent plus sur ce téléphone.") { BoutonBandeau("Débloquer") { app.agir { moteur.bloquer(c.numero, false) } } }
        c.cleChangee -> Bandeau(R.drawable.ic_circle_alert, "$qui a changé de téléphone ou réinstallé SewaSMS. En cas de doute, appelez avant de continuer.") { BoutonBandeau("Continuer, 1 SMS", relier) }
        c.etat == EtatContact.SUSPENDU -> Bandeau(
            R.drawable.ic_circle_alert, "Les codes étaient différents. Vos messages pourraient être lus par quelqu’un d’autre.",
        ) { BoutonBandeau("Recommencer, 1 SMS", relier) }
        c.telephone && !c.peutEcrire -> Bandeau(R.drawable.ic_message_square, "SMS ordinaires : certaines fonctions sont limitées.") {
            BoutonLien("En savoir plus", Modifier.padding(start = 36.dp)) { detail = true }
        }
    }
    if (detail && !c.peutEcrire) AlertDialog(
        { detail = false }, shape = RoundedCornerShape(Rayon.bulle), containerColor = couleurs.surface, titleContentColor = couleurs.texte, textContentColor = couleurs.secondaire,
        title = { Text("Fonctions limitées", style = Style.titre) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("SewaSMS n’a pas encore reçu de réponse du téléphone ${avec("de", qui)}. Vous pouvez écrire sans attendre.", style = Style.moyen)
                Text("Vos textes partent en SMS ordinaires, sans chiffrement.", style = Style.moyen)
                Text("Vos photos et vos messages vocaux partent aussi, mais $qui ne les ouvrira que si SewaSMS est sur son téléphone. Sinon, des SMS illisibles s’affichent.", style = Style.moyen)
                Text("Vous ne saurez pas si un message est reçu, et vous ne pourrez pas l’effacer à distance.", style = Style.moyen)
                Text("Tout s’active seul dès que son téléphone répond.", style = Style.moyen)
            }
        },
        confirmButton = {
            if (c.etat == EtatContact.ATTENTE) BoutonLien("Vérifier à nouveau, 1 SMS", souligne = false) {
                detail = false
                relier()
            }
        },
        dismissButton = { BoutonLien("Fermer", couleur = couleurs.texte, souligne = false) { detail = false } },
    )
}

@Composable
private fun SupprimerMessage(c: Contact, m: Message, fermer: () -> Unit) {
    val app = application
    val pourTous = app.moteur.peutSupprimerPourTous(c, m)
    val parti = !m.recu && !m.changement.supprime && m.etat != EtatMessage.ATTENTE && m.etat != EtatMessage.NON_ENVOYE && m.etat != EtatMessage.ANNULE
    AlertDialog(
        fermer, shape = RoundedCornerShape(Rayon.bulle), containerColor = couleurs.surface, titleContentColor = couleurs.texte, textContentColor = couleurs.secondaire,
        title = { Text("Supprimer le message", style = Style.titre) },
        text = {
            Text(
                when {
                    pourTous -> "« Pour tous » l’efface aussi du téléphone ${avec("de", prenom(c.nom))}."
                    parti && m.ordinaire -> "Il sera effacé de ce téléphone. ${prenom(c.nom)} le gardera : un SMS ordinaire ne peut pas être effacé à distance."
                    parti -> "Il sera effacé de ce téléphone. ${prenom(c.nom)} le gardera."
                    else -> "Il sera effacé de ce téléphone."
                },
                style = Style.normal,
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (pourTous) BoutonLien("Supprimer pour tous, ${sms(app.moteur.nbSmsSuppression(c))}", couleur = couleurs.erreur, souligne = false) {
                    fermer()
                    app.agir { moteur.supprimerPourTous(m.id) }
                }
                BoutonLien(if (pourTous) "Supprimer pour moi" else "Supprimer", couleur = couleurs.erreur, souligne = false) {
                    fermer()
                    app.agir { supprimerMessage(m) }
                }
                BoutonLien("Garder", couleur = couleurs.texte, souligne = false, action = fermer)
            }
        },
    )
}

@Composable
private fun EnteteModification(detail: String, fermer: () -> Unit) = Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text("Modifier le message", style = Style.moyenFort, color = couleurs.texte)
        Text(detail, style = Style.petit, color = couleurs.secondaire)
    }
    BoutonIcone(R.drawable.ic_x, "Abandonner la modification", action = fermer)
}

@Composable
private fun BoutonBandeau(texte: String, action: () -> Unit) = BoutonPrincipal(texte, Modifier.padding(start = 16.dp, bottom = 12.dp), action = action)

@Composable
private fun Saisie(
    texte: String, changer: (String) -> Unit, nb: Int, modification: Boolean, c: Contact, dictee: Dictee.Etat?, commencer: () -> Boolean, envoyerVoix: () -> Unit,
    photo: () -> Unit, entete: @Composable () -> Unit, envoyer: () -> Unit,
) {
    val bord = couleurs.fond
    Column(Modifier.background(couleurs.saisie)) {
        entete()
        Row(
            Modifier.navigationBarsPadding().imePadding().padding(horizontal = 14.dp, vertical = 12.dp), Arrangement.spacedBy(if (dictee == null) 10.dp else 0.dp),
            if (dictee == null) Alignment.Bottom else Alignment.CenterVertically,
        ) {
            if (dictee != null) LigneDictee(c, dictee)
            else {
                if (!modification && c.telephone) Box(
                    Modifier.size(56.dp).clip(CircleShape).background(Noir).border(1.dp, bord, CircleShape).clickable(role = Role.Button, onClick = photo), Alignment.Center,
                ) { Icone(R.drawable.ic_image, 24.dp, Color.White, "Joindre une photo") }
                CompositionLocalProvider(LocalCouleurs provides Sombre) {
                    Champ(
                        texte, "Message", Modifier.weight(1f), lignes = 5, clavier = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), fond = Noir, bord = bord,
                        fin = if (nb > 0) sms(nb) else null,
                    ) { if (it.toByteArray().size <= 2000) changer(it) }
                }
            }
            // Le même bouton du début à la fin : le doigt peut y rester pendant tout l'enregistrement.
            val micro = texte.isBlank() && !modification && c.telephone
            BoutonAction(
                micro, dictee, if (modification) "Envoyer la modification" else "Envoyer",
                if (dictee != null) dictee.etape != Dictee.Etape.PREPARATION else micro || nb > 0, commencer, envoyerVoix, envoyer,
            )
        }
    }
}

@Composable
private fun Bulle(recu: Boolean, image: Boolean = false, options: (() -> Unit)? = null, menu: @Composable () -> Unit = {}, contenu: @Composable ColumnScope.() -> Unit) {
    val c = couleurs
    val forme = RoundedCornerShape(Rayon.bulle, Rayon.bulle, if (recu) Rayon.bulle else Rayon.coin, if (recu) Rayon.coin else Rayon.bulle)
    Box(Modifier.fillMaxWidth(), if (recu) Alignment.CenterStart else Alignment.CenterEnd) {
        Box { menu() }
        Column(
            (if (image) Modifier.width(264.dp) else Modifier.widthIn(max = 280.dp)).clip(forme)
                .then(if (recu) Modifier.background(c.fond).border(1.dp, c.contour, forme) else Modifier.background(c.inverse.fond))
                .then(if (options != null) Modifier.combinedClickable(onLongClickLabel = "Options du message", onLongClick = options, onClick = {}) else Modifier)
                .padding(if (image) PaddingValues(7.dp) else PaddingValues(horizontal = 18.dp, vertical = 12.dp)),
        ) { CompositionLocalProvider(LocalCouleurs provides if (recu) c else c.inverse) { contenu() } }
    }
}

@Composable
private fun BulleMessage(n: Navigation, c: Contact, m: Message, envoi: Transfert?, arrivee: Transfert?, corriger: () -> Unit, supprimer: () -> Unit) {
    val app = application
    val presse = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    // SMS que l'entraide enverrait pour ce message, ou null si elle ne peut pas aider.
    val parEntraide = remember(c, m, app.entraide.liaison.active) {
        if (app.entraide.liaison.active && app.entraide.liaison.sanction?.suspend != true && app.moteur.peutConfier(c, m)) app.moteur.nbSmsRelais(m) else null
    }
    val reseauDisponible = app.pompe.reseau.collectAsStateWithLifecycle().value == sewachat.app.Reseau.DISPONIBLE
    Bulle(m.recu, m.genre == Genre.IMAGE, { menu = true }, {
        DropdownMenu(menu, { menu = false }, containerColor = couleurs.surface) {
            @Composable fun Choix(nom: String, couleur: Color = couleurs.texte, action: () -> Unit) =
                DropdownMenuItem({ Text(nom, style = Style.normal, color = couleur) }, {
                    menu = false
                    action()
                })
            if (m.genre == Genre.TEXTE && !m.changement.supprime && m.etat != EtatMessage.ILLISIBLE) Choix("Copier") { presse.setText(AnnotatedString(m.texte)) }
            if (app.moteur.peutCorriger(c, m)) Choix("Modifier", action = corriger)
            if (!m.recu && c.peutComposer && !m.changement.supprime && (m.etat == EtatMessage.NON_CONFIRME || m.etat == EtatMessage.NON_ENVOYE || m.etat == EtatMessage.ANNULE))
                Choix("Renvoyer") { app.agir { moteur.renvoyer(m.id) } }
            if (parEntraide != null && m.etat != EtatMessage.ATTENTE) Choix("Demander à l’entraide, ${sms(parEntraide)}") { app.entraide.confier(m.id) }
            if (m.recu && c.telephone && remember(m) { app.moteur.preuve(m.id) } != null) Choix("Signaler") { n.aller(Ecran.Signaler(c.numero, m.id)) }
            Choix("Supprimer", couleurs.erreur, supprimer)
        }
    }) {
        val marge = if (m.genre == Genre.IMAGE) Modifier.padding(horizontal = 8.dp) else Modifier
        if (m.changement.supprime) {
            Text("Message supprimé", style = Style.normal, color = couleurs.secondaire)
            if (m.changement == Changement.SUPPR_ECHEC) {
                Text("${prenom(c.nom)} le voit encore : le SMS n’est pas parti.", style = Style.petit, color = couleurs.erreur)
                if (app.moteur.peutSupprimerPourTous(c, m)) BoutonLien("Réessayer, ${sms(app.moteur.nbSmsSuppression(c))}", icone = R.drawable.ic_refresh_cw) { app.agir { moteur.supprimerPourTous(m.id) } }
            }
            Text(heure(m.date), Modifier.align(Alignment.End).padding(top = 4.dp), style = Style.petit, color = couleurs.secondaire)
            return@Bulle
        }
        if (m.etat == EtatMessage.ILLISIBLE) Text(
            "Message illisible sur ce téléphone. Écrivez à ${prenom(c.nom)} dès que vous avez du crédit : la suite s’affichera.", style = Style.normal, color = couleurs.secondaire,
        )
        else if (m.genre == Genre.TEXTE) Text(m.texte, style = Style.normal, color = couleurs.texte)
        else if (m.genre == Genre.VOIX) LectureVocale(m, couleurs.texte, couleurs.bordureChamp, couleurs.action, couleurs.surAction)
        else {
            Vignette(m, { menu = true }) { n.aller(Ecran.PleinEcran(m.id)) }
            if (m.recu) VersionNette(c, m, arrivee)
        }
        if (!m.recu && envoi != null && envoi.etat == EtatTransfert.A_PREPARER) Text("Préparation de la version nette", marge.padding(top = 8.dp), style = Style.moyen, color = couleurs.texte)
        // Un texte d'un seul SMS n'a pas besoin de barre.
        val suivi = !m.recu && envoi != null && !envoi.ordinaire && (!envoi.reponse || m.genre == Genre.IMAGE)
        if (suivi && envoi != null && envoi.etat == EtatTransfert.ENVOI && envoi.objectif > 1) {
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
            // Une fois les téléphones reliés, ce qui n'est pas chiffré doit se voir.
            if (m.clair && c.peutEcrire) Text(when (m.genre) { Genre.TEXTE -> "SMS ordinaire"; Genre.IMAGE -> "Non chiffrée"; Genre.VOIX -> "Non chiffré" }, style = Style.petit, color = couleurs.secondaire)
            if (m.changement == Changement.MODIFIE) Text("Modifié", style = Style.petit, color = couleurs.secondaire)
            if (m.changement == Changement.MODIF_EN_COURS) Text("Modification", style = Style.petit, color = couleurs.secondaire)
            if (!m.recu) EtatEnvoi(m, envoi)
        }
        if (m.changement == Changement.MODIF_ECHEC) {
            Text("Modification non envoyée", marge, style = Style.petit, color = couleurs.erreur)
            if (app.moteur.peutCorriger(c, m)) BoutonLien("Réessayer, ${sms(app.moteur.nbSmsCorrection(c, m, m.texte))}", icone = R.drawable.ic_refresh_cw) { app.agir { moteur.corriger(m.id, m.texte) } }
        }
        if (m.etat == EtatMessage.NON_ENVOYE && c.peutComposer && parEntraide == null)
            BoutonLien("Renvoyer", icone = R.drawable.ic_refresh_cw) { app.agir { moteur.renvoyer(m.id) } }
        if (!m.recu && m.etat == EtatMessage.ATTENTE && (envoi == null || (envoi.objectif == 1 || envoi.ordinaire) && !reseauDisponible)) BoutonLien("Annuler") { app.agir { moteur.annuler(m.id) } }
        if (m.etat == EtatMessage.NON_ENVOYE) Text("Si l’échec se répète, vérifiez votre crédit SMS.", marge, style = Style.petit, color = couleurs.secondaire)
    }
    if (parEntraide != null && m.etat == EtatMessage.NON_ENVOYE) Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.End, Alignment.CenterVertically) {
        BoutonLien("Réessayer") { app.agir { moteur.renvoyer(m.id) } }
        Button(
            { app.entraide.confier(m.id) }, Modifier.weight(1f, false).padding(start = 4.dp).heightIn(min = 48.dp), shape = RoundedCornerShape(Rayon.bouton),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), colors = ButtonDefaults.buttonColors(couleurs.action, couleurs.surAction),
        ) {
            Icone(R.drawable.ic_hand_heart, 20.dp, couleurs.surAction)
            Text("Demander à l’entraide, ${sms(parEntraide)}", Modifier.padding(start = 8.dp), style = Style.moyenFort)
        }
    }
}

@Composable
private fun EtatEnvoi(m: Message, envoi: Transfert?) {
    val c = couleurs
    val absent = application.pompe.reseau.collectAsStateWithLifecycle().value != sewachat.app.Reseau.DISPONIBLE
    when (m.etat) {
        EtatMessage.ATTENTE -> Etat(R.drawable.ic_clock, if (absent) "En attente du réseau" else "En attente")
        // Tout est parti : la réponse de l'autre téléphone n'est pas indispensable.
        EtatMessage.EN_COURS -> if (envoi?.etat == EtatTransfert.ENVOI && !envoi.reponse) Etat(R.drawable.ic_clock, "Envoi") else Etat(R.drawable.ic_check, "Envoyé")
        EtatMessage.RECU -> Etat(R.drawable.ic_check_check, "Reçu")
        EtatMessage.ENVOYE, EtatMessage.NON_CONFIRME -> Etat(R.drawable.ic_check, "Envoyé")
        EtatMessage.CONFIE -> Etat(R.drawable.ic_clock, "Confié")
        EtatMessage.RELAYE -> Etat(R.drawable.ic_check, "Envoyé grâce à l’entraide")
        EtatMessage.NON_ENVOYE -> Etat(R.drawable.ic_circle_alert, "Non envoyé", c.erreur)
        EtatMessage.ANNULE -> Etat(R.drawable.ic_x, "Annulé")
        EtatMessage.ARRIVE, EtatMessage.ILLISIBLE -> Unit
    }
}

@Composable
private fun Etat(@DrawableRes icone: Int, texte: String, couleur: Color = couleurs.secondaire) =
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
private fun Vignette(m: Message, options: () -> Unit, ouvrir: () -> Unit) {
    val b = image(m.image)
    val forme = RoundedCornerShape(Rayon.photo)
    Box(Modifier.fillMaxWidth().aspectRatio(if (b == null) 1.5f else (b.width.toFloat() / b.height).coerceIn(0.8f, 1.9f)).clip(forme).background(couleurs.creux).combinedClickable(onClickLabel = "Agrandir", onLongClickLabel = "Options du message", onLongClick = options, onClick = ouvrir)) {
        if (b != null) Image(b.asImageBitmap(), if (m.recu) "Photo reçue" else "Photo envoyée", Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
        if (m.recu && m.mode == Mode.APERCU) Text(
            "Aperçu", Modifier.padding(8.dp).background(couleurs.surface, forme).padding(horizontal = 8.dp, vertical = 2.dp),
            style = Style.petit.copy(fontWeight = Style.fort.fontWeight), color = couleurs.texte,
        )
    }
}
