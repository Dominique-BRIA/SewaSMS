package sewachat.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sewachat.app.Theme

/** Les seules couleurs de l'application (docs/regles-interface.md, section 6). */
class Couleurs(
    val fond: Color, val surface: Color, val envoye: Color, val bordure: Color, val bordureChamp: Color,
    val texte: Color, val secondaire: Color, val action: Color, val actionTexte: Color, val surAction: Color, val erreur: Color,
)

val Clair = Couleurs(
    fond = Color(0xFFF7F7F7), surface = Color(0xFFFFFFFF), envoye = Color(0xFFE6E6E3), bordure = Color(0xFFDEDEDA), bordureChamp = Color(0xFF858580),
    texte = Color(0xFF1A1A19), secondaire = Color(0xFF5A5A56), action = Color(0xFF0052CC), actionTexte = Color(0xFF0052CC), surAction = Color.White,
    erreur = Color(0xFFB3261E),
)
val Sombre = Couleurs(
    fond = Color(0xFF141414), surface = Color(0xFF1F1F1E), envoye = Color(0xFF30302E), bordure = Color(0xFF3A3A37), bordureChamp = Color(0xFF7A7A75),
    texte = Color(0xFFF0F0EE), secondaire = Color(0xFFB0B0AB), action = Color(0xFF0052CC), actionTexte = Color(0xFF86B4FF), surAction = Color.White,
    erreur = Color(0xFFF5948C),
)

val LocalCouleurs = staticCompositionLocalOf { Clair }
val couleurs @Composable get() = LocalCouleurs.current

object Style {
    val petit = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    val moyen = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
    val normal = TextStyle(fontSize = 16.sp, lineHeight = 23.sp)
    val fort = normal.copy(fontWeight = FontWeight.SemiBold)
    val moyenFort = moyen.copy(fontWeight = FontWeight.SemiBold)
    val titre = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
    val chiffres = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val grand = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold)
}

object Rayon {
    val champ = 8.dp
    val bulle = 12.dp
}

@Composable
fun estSombre(t: Theme) = when (t) {
    Theme.TELEPHONE -> isSystemInDarkTheme()
    Theme.CLAIR -> false
    Theme.SOMBRE -> true
}

@Composable
fun ThemeSewaChat(sombre: Boolean, contenu: @Composable () -> Unit) {
    val c = if (sombre) Sombre else Clair
    val base = if (sombre) darkColorScheme() else lightColorScheme()
    // Aucun composant ne doit retomber sur les couleurs par défaut de Material.
    val m = base.copy(
        primary = c.action, onPrimary = c.surAction, primaryContainer = c.envoye, onPrimaryContainer = c.texte,
        secondary = c.actionTexte, onSecondary = c.fond, secondaryContainer = c.envoye, onSecondaryContainer = c.texte,
        background = c.fond, onBackground = c.texte, surface = c.surface, onSurface = c.texte, surfaceVariant = c.envoye,
        onSurfaceVariant = c.secondaire, surfaceTint = c.surface, surfaceContainer = c.surface, surfaceContainerHigh = c.surface,
        surfaceContainerHighest = c.envoye, surfaceContainerLow = c.surface, surfaceContainerLowest = c.surface,
        outline = c.bordureChamp, outlineVariant = c.bordure, error = c.erreur, onError = c.fond,
    )
    MaterialTheme(colorScheme = m) { CompositionLocalProvider(LocalCouleurs provides c, content = contenu) }
}
