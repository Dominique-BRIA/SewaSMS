package sewachat.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sewachat.app.App
import sewachat.app.R
import sewachat.app.app
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

val application: App @Composable get() = LocalContext.current.app

/** Relit [lire] à chaque changement de la base ou d'une des [cles]. */
@Composable
fun <T> donnees(initial: T, vararg cles: Any?, lire: App.() -> T): State<T> {
    val a = application
    val version by a.version.collectAsStateWithLifecycle()
    return produceState(initial, version, *cles) { value = withContext(Dispatchers.IO) { a.lire() } }
}

@Composable
fun Icone(@DrawableRes id: Int, taille: Dp = 20.dp, couleur: Color = couleurs.texte, nom: String? = null) =
    Icon(painterResource(id), nom, Modifier.size(taille), couleur)

@Composable
fun BoutonIcone(@DrawableRes id: Int, nom: String, actif: Boolean = true, plein: Boolean = false, action: () -> Unit) {
    val c = couleurs
    IconButton(
        action, Modifier.size(48.dp).then(if (plein) Modifier.clip(RoundedCornerShape(Rayon.champ)).background(c.action) else Modifier), enabled = actif,
    ) { Icone(id, 24.dp, if (plein) c.surAction else if (actif) c.texte else c.secondaire, nom) }
}

@Composable
fun BoutonPrincipal(texte: String, modifier: Modifier = Modifier, @DrawableRes icone: Int? = null, actif: Boolean = true, action: () -> Unit) {
    val c = couleurs
    Button(
        action, modifier.heightIn(min = 48.dp), enabled = actif, shape = RoundedCornerShape(Rayon.champ), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(c.action, c.surAction, c.envoye, c.secondaire),
    ) {
        icone?.let {
            Icone(it, 20.dp, if (actif) c.surAction else c.secondaire)
            Spacer(Modifier.width(8.dp))
        }
        Text(texte, style = Style.fort)
    }
}

@Composable
fun BoutonSecond(texte: String, modifier: Modifier = Modifier, action: () -> Unit) {
    OutlinedButton(
        action, modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(Rayon.champ), border = BorderStroke(1.dp, couleurs.bordureChamp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = couleurs.texte),
    ) { Text(texte, style = Style.fort) }
}

@Composable
fun BoutonLien(texte: String, modifier: Modifier = Modifier, @DrawableRes icone: Int? = null, couleur: Color = couleurs.actionTexte, action: () -> Unit) {
    TextButton(action, modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(Rayon.champ), contentPadding = PaddingValues(horizontal = 8.dp)) {
        icone?.let {
            Icone(it, 20.dp, couleur)
            Spacer(Modifier.width(8.dp))
        }
        Text(texte, style = Style.moyenFort, color = couleur)
    }
}

@Composable
fun Barre(titre: String, sousTitre: String? = null, retour: (() -> Unit)?, fermer: Boolean = false, avatar: String? = null, surTitre: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.background(couleurs.surface).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (retour != null) BoutonIcone(if (fermer) R.drawable.ic_x else R.drawable.ic_arrow_left, if (fermer) "Fermer" else "Retour", action = retour)
            Row(
                Modifier.weight(1f).then(if (surTitre != null) Modifier.clip(RoundedCornerShape(Rayon.champ)).clickable(onClickLabel = "Voir le contact", onClick = surTitre) else Modifier).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                avatar?.let { Avatar(it, 36.dp) }
                Column(Modifier.padding(start = if (retour == null) 12.dp else 8.dp).semantics { heading() }) {
                    Text(titre, style = if (sousTitre == null) Style.titre else Style.fort, color = couleurs.texte, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    sousTitre?.let { Text(it, style = Style.petit, color = couleurs.secondaire, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            actions()
        }
        HorizontalDivider(color = couleurs.bordure)
    }
}

@Composable
fun Avatar(nom: String, taille: Dp = 44.dp, style: TextStyle = if (taille < 40.dp) Style.petit else Style.moyen) {
    Box(Modifier.size(taille).background(couleurs.envoye, CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Text(initiales(nom), style = style.copy(fontWeight = Style.fort.fontWeight), color = couleurs.texte)
    }
}

@Composable
fun Titre(texte: String) = Text(
    texte, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() }, style = Style.moyenFort, color = couleurs.secondaire,
)

@Composable
fun Carte(modifier: Modifier = Modifier, contenu: @Composable ColumnScope.() -> Unit) = Column(
    modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(Rayon.bulle)).background(couleurs.surface)
        .border(1.dp, couleurs.bordure, RoundedCornerShape(Rayon.bulle)),
    content = contenu,
)

@Composable
fun Separation() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = couleurs.bordure)

@Composable
fun Champ(valeur: String, invite: String, modifier: Modifier = Modifier, @DrawableRes icone: Int? = null, lignes: Int = 1, clavier: KeyboardOptions = KeyboardOptions.Default, changer: (String) -> Unit) {
    val c = couleurs
    BasicTextField(
        valeur, changer, modifier.semantics { contentDescription = invite }, textStyle = Style.normal.copy(color = c.texte), cursorBrush = SolidColor(c.actionTexte),
        maxLines = lignes, singleLine = lignes == 1, keyboardOptions = clavier,
    ) { champ ->
        Row(
            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(Rayon.champ)).background(c.surface).border(1.dp, c.bordureChamp, RoundedCornerShape(Rayon.champ))
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icone?.let {
                Icone(it, 20.dp, c.secondaire)
                Spacer(Modifier.width(8.dp))
            }
            Box(Modifier.weight(1f)) {
                if (valeur.isEmpty()) Text(invite, style = Style.normal, color = c.secondaire, maxLines = 1, overflow = TextOverflow.Ellipsis)
                champ()
            }
        }
    }
}

@Composable
fun Interrupteur(titre: String, detail: String, actif: Boolean, modifier: Modifier = Modifier, changer: (Boolean) -> Unit) {
    val c = couleurs
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Switch) { changer(!actif) }.heightIn(min = 64.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(titre, style = Style.fort, color = c.texte)
            Text(detail, style = Style.petit, color = c.secondaire)
        }
        Switch(
            actif, null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = c.surAction, checkedTrackColor = c.action, uncheckedThumbColor = c.surface, uncheckedTrackColor = c.bordureChamp, uncheckedBorderColor = c.bordureChamp,
            ),
        )
    }
}

@Composable
fun Bandeau(@DrawableRes icone: Int, texte: String, contenu: @Composable () -> Unit = {}) {
    Column(Modifier.background(couleurs.surface)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icone(icone)
            Text(texte, Modifier.padding(start = 8.dp), style = Style.moyen, color = couleurs.texte)
        }
        contenu()
        HorizontalDivider(color = couleurs.bordure)
    }
}

@Composable
fun Vide(@DrawableRes icone: Int, texte: String, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally,
) {
    Icone(icone, 32.dp, couleurs.secondaire)
    Text(texte, Modifier.padding(top = 12.dp), style = Style.normal, color = couleurs.secondaire, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

@Composable
fun Confirmation(titre: String, texte: String, oui: String, non: String, fermer: () -> Unit, efface: Boolean = true, action: () -> Unit) {
    val c = couleurs
    AlertDialog(
        fermer, shape = RoundedCornerShape(Rayon.bulle), containerColor = c.surface, titleContentColor = c.texte, textContentColor = c.secondaire,
        title = { Text(titre, style = Style.titre) }, text = { Text(texte, style = Style.normal) },
        confirmButton = {
            BoutonLien(oui, couleur = if (efface) c.erreur else c.actionTexte) {
                fermer()
                action()
            }
        },
        dismissButton = { BoutonLien(non, couleur = c.texte, action = fermer) },
    )
}

// ---------------------------------------------------------------------- Textes

fun initiales(nom: String): String {
    val m = nom.split(' ', '-').filter { it.firstOrNull()?.isLetter() == true }
    return when {
        m.isEmpty() -> nom.filter { it.isDigit() }.takeLast(2)
        m.size == 1 -> m[0].take(2)
        else -> "${m[0][0]}${m[1][0]}"
    }.uppercase()
}

/** « Estelle Fotso » devient « Estelle ». Un numéro reste entier. */
fun prenom(nom: String) = if (nom.firstOrNull()?.isLetter() == true) nom.substringBefore(' ') else nom

/** « de Junior », « d’Estelle » ; « que Junior », « qu’Estelle ». */
fun avec(mot: String, nom: String): String {
    val voyelle = java.text.Normalizer.normalize(nom.take(1), java.text.Normalizer.Form.NFD).firstOrNull()?.let { it.lowercaseChar() in "aeiouy" } == true
    return if (voyelle) mot.dropLast(1) + "’" + nom else "$mot $nom"
}

fun sms(n: Int) = "$n SMS"

private fun jours(de: Long, a: Long): Int {
    fun minuit(t: Long) = Calendar.getInstance().apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return Math.round((minuit(a) - minuit(de)) / 86_400_000.0).toInt()
}

fun heure(t: Long): String = SimpleDateFormat("HH 'h' mm", Locale.FRANCE).format(Date(t))

fun jour(t: Long): String = when (jours(t, System.currentTimeMillis())) {
    0 -> "Aujourd’hui"
    1 -> "Hier"
    else -> SimpleDateFormat("d MMM", Locale.FRANCE).format(Date(t))
}

fun quand(t: Long) = if (jours(t, System.currentTimeMillis()) == 0) heure(t) else jour(t)

fun duree(ms: Long): String {
    val s = (ms / 1000.0)
    return when {
        s < 10 -> String.format(Locale.FRANCE, "%.1f s", s)
        s < 60 -> "${Math.round(s)} s"
        else -> "${Math.round(s) / 60} min ${Math.round(s) % 60}"
    }
}

/** « 0:07 » pour [ms] millisecondes. */
fun minutes(ms: Int) = "${ms / 60_000}:${"%02d".format(ms / 1000 % 60)}"

/** Durée approximative d'un envoi de [n] SMS, arrondie. */
fun dureeEnvoi(n: Int): String {
    val s = n * 2.1
    return if (s < 60) "environ ${maxOf(5, (Math.ceil(s / 5) * 5).toInt())} s"
    else {
        val a = (Math.round(s / 15) * 15).toInt()
        "environ ${a / 60} min" + if (a % 60 > 0) " ${a % 60}" else ""
    }
}
