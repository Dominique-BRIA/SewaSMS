package sewachat.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sewachat.app.Dictee
import sewachat.app.Enregistreur
import sewachat.app.R
import sewachat.app.Vocal
import sewachat.protocole.Contact
import sewachat.protocole.Message
import sewachat.protocole.Mode
import sewachat.protocole.Voix

/** Les barres d'une voix. [lu] : la part déjà entendue, de 0 à 1. */
@Composable
fun Ondes(niveaux: List<Float>, modifier: Modifier, couleur: Color, attenue: Color = couleur, lu: Float = 1f) = Canvas(modifier) {
    if (niveaux.isEmpty()) return@Canvas
    val pas = size.width / niveaux.size
    val largeur = pas * 0.55f
    niveaux.forEachIndexed { i, n ->
        val h = maxOf(largeur, n * size.height)
        drawRoundRect(
            if ((i + 0.5f) / niveaux.size <= lu) couleur else attenue,
            Offset(i * pas + (pas - largeur) / 2, (size.height - h) / 2), Size(largeur, h), CornerRadius(largeur / 2),
        )
    }
}

@Composable
fun BoutonRond(@DrawableRes icone: Int, nom: String, fond: Color, couleur: Color, taille: Dp = 40.dp, action: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = nom, role = Role.Button, onClick = action).semantics { contentDescription = nom }, Alignment.Center,
) { Box(Modifier.size(taille).background(fond, CircleShape), Alignment.Center) { Icone(icone, taille / 2, couleur) } }

/** La lecture d'un message vocal : bouton, barres et durée. */
@Composable
fun LectureVocale(m: Message, texte: Color, discret: Color, fondBouton: Color, surBouton: Color) {
    val app = application
    val vocal by produceState(m.image?.let { app.vocaux.dejaLu(it) }, m.image) { value = m.image?.let { withContext(Dispatchers.IO) { app.vocaux.lire(it) } } }
    val portee = rememberCoroutineScope()
    val contexte = LocalContext.current
    LigneLecture(m.id, vocal, m.duree, texte, discret, fondBouton, surBouton, Modifier.width(232.dp)) {
        // Touché avant que le son soit prêt : la lecture commence dès qu'il l'est.
        portee.launch {
            val v = vocal ?: m.image?.let { withContext(Dispatchers.IO) { app.vocaux.lire(it) } }
            if (v != null) app.lecteur.basculer(m.id, v) else Toast.makeText(contexte, "Ce message vocal ne peut pas être lu.", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun LigneLecture(cle: Any, vocal: Vocal?, duree: Int, texte: Color, discret: Color, fondBouton: Color, surBouton: Color, modifier: Modifier, basculer: () -> Unit) {
    val app = application
    val lecture = app.lecteur.etat.collectAsStateWithLifecycle().value?.takeIf { it.cle == cle }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        BoutonRond(
            if (lecture?.enLecture == true) R.drawable.ic_pause else R.drawable.ic_play, if (lecture?.enLecture == true) "Mettre en pause" else "Écouter", fondBouton, surBouton, action = basculer,
        )
        Ondes(vocal?.niveaux ?: List(28) { 0f }, Modifier.padding(horizontal = 8.dp).weight(1f).height(28.dp), texte, discret, lecture?.position ?: 0f)
        Text(minutes(if (lecture != null) (lecture.position * duree).toInt() else duree), Modifier.widthIn(min = 32.dp), style = Style.petit, color = texte, textAlign = TextAlign.End)
    }
}

/** Arrête le micro et le son quand la conversation n'est plus à l'écran. L'enregistrement est gardé, prêt à envoyer. */
@Composable
fun SuivreVoix(numero: String) {
    val app = application
    val activite = LocalActivity.current
    fun quitter() {
        if (activite?.isChangingConfigurations == true) return
        app.dictee.terminer()
        app.lecteur.arreter()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { quitter() }
    DisposableEffect(numero) {
        onDispose {
            quitter()
            app.dictee.avis.value = null
        }
    }
}

/** Ce qui remplace le champ pendant un message vocal. */
@Composable
fun RowScope.LigneDictee(c: Contact, e: Dictee.Etat) {
    val app = application
    val k = couleurs
    val vue = LocalView.current
    val micro by app.enregistreur.etat.collectAsStateWithLifecycle()
    val qualite = app.reglages.choix.collectAsStateWithLifecycle().value.voix
    DisposableEffect(e.etape) {
        vue.keepScreenOn = e.etape == Dictee.Etape.MICRO
        onDispose { vue.keepScreenOn = false }
    }
    val duree = micro?.duree ?: 0
    LaunchedEffect(duree >= Voix.DUREE_MAX) { if (duree >= Voix.DUREE_MAX) app.dictee.terminer() }
    if (e.tenu) Spacer(Modifier.width(12.dp)) else BoutonIcone(R.drawable.ic_trash_2, "Supprimer le message vocal") { app.dictee.abandonner() }
    if (e.etape == Dictee.Etape.PRETE && e.vocal != null && e.octets != null) {
        Column(Modifier.weight(1f)) {
            LigneLecture("dictee", e.vocal, e.vocal.duree, k.texte, k.bordureChamp, k.action, k.surAction, Modifier.fillMaxWidth()) { app.lecteur.basculer("dictee", e.vocal) }
            Text(sms(app.moteur.nbSmsVoix(c, e.octets.size)), Modifier.padding(start = 56.dp), style = Style.petit, color = k.secondaire)
        }
        Spacer(Modifier.width(8.dp))
        return
    }
    if (e.etape == Dictee.Etape.PREPARATION) return Text("Préparation du message vocal", Modifier.weight(1f).heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 8.dp), style = Style.moyen, color = k.secondaire)
    Column(Modifier.widthIn(min = 88.dp).padding(start = 4.dp)) {
        Text(minutes(duree), style = Style.fort, color = k.texte)
        val octets = minOf(duree / 1000 * qualite.octetsParSeconde, app.moteur.budget(c, Mode.DETAILLEE))
        Text(if (duree < 1000) "Parlez" else "environ ${sms(app.moteur.nbSmsVoix(c, octets))}", style = Style.petit, color = k.secondaire)
    }
    if (e.tenu) {
        Icone(R.drawable.ic_arrow_left, 16.dp, k.secondaire)
        Text("Glissez pour annuler", Modifier.weight(1f).padding(horizontal = 4.dp), style = Style.petit, color = k.secondaire)
    } else {
        val n = micro?.niveaux.orEmpty()
        Ondes(List(Enregistreur.BARRES - n.size) { 0f } + n, Modifier.weight(1f).padding(horizontal = 8.dp).height(28.dp), k.texte)
        BoutonIcone(R.drawable.ic_square, "Arrêter et écouter") { app.dictee.terminer() }
    }
}

/**
 * Le bouton de droite : micro quand il n'y a rien à envoyer, envoi sinon.
 * Toucher le micro lance l'enregistrement ; le garder enfoncé envoie au lever du doigt, glisser à gauche annule.
 */
@Composable
fun BoutonAction(micro: Boolean, dictee: Dictee.Etat?, nomEnvoi: String, actif: Boolean, commencer: () -> Boolean, envoyerVoix: () -> Unit, envoyer: () -> Unit) {
    val app = application
    val k = couleurs
    val parler by rememberUpdatedState(micro && dictee == null)
    val lancer by rememberUpdatedState(commencer)
    val possible by rememberUpdatedState(actif)
    val action by rememberUpdatedState(if (dictee != null) envoyerVoix else envoyer)
    val nom = when {
        parler -> "Enregistrer un message vocal"
        dictee != null -> "Envoyer le message vocal"
        else -> nomEnvoi
    }
    val tenu = dictee?.tenu == true && dictee.etape == Dictee.Etape.MICRO
    Box(
        Modifier.size(56.dp).scale(if (tenu) 1.3f else 1f).clip(CircleShape).background(if (tenu) Noir else if (actif) Color.White else k.creux)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = nom
                if (!possible) disabled()
                onClick {
                    if (parler) {
                        if (lancer()) app.dictee.liberer()
                    } else if (possible) action()
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val debut = awaitFirstDown()
                    debut.consume()
                    if (!parler) {
                        if (waitForUpOrCancellation() != null && possible) action()
                        return@awaitEachGesture
                    }
                    if (!lancer()) {
                        waitForUpOrCancellation()
                        return@awaitEachGesture
                    }
                    while (true) {
                        val p = awaitPointerEvent().changes.firstOrNull { it.id == debut.id }
                        // Geste interrompu par le téléphone : l'enregistrement continue.
                        if (p == null) {
                            app.dictee.liberer()
                            break
                        }
                        if (p.position.x < -96.dp.toPx()) {
                            app.dictee.abandonner()
                            p.consume()
                            break
                        }
                        if (!p.pressed) {
                            if (p.uptimeMillis - debut.uptimeMillis < APPUI_COURT) app.dictee.liberer() else action()
                            p.consume()
                            break
                        }
                        p.consume()
                    }
                }
            },
        Alignment.Center,
    ) { Icone(if (parler || tenu) R.drawable.ic_mic else R.drawable.ic_send_horizontal, 24.dp, if (tenu) Color.White else if (actif) Noir else k.secondaire) }
}

private const val APPUI_COURT = 500L

/** Ce qui a empêché d'enregistrer, au-dessus du champ. */
@Composable
fun AvisVoix(texte: String, reglages: Boolean, fermer: () -> Unit) {
    val contexte = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(texte, style = Style.moyen, color = couleurs.texte)
            if (reglages) BoutonLien("Ouvrir les réglages") {
                fermer()
                contexte.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", contexte.packageName, null)))
            }
        }
        BoutonIcone(R.drawable.ic_x, "Fermer", action = fermer)
    }
}
