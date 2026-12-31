package sewachat.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sewachat.app.R
import sewachat.app.Theme

/** Le fond des en-têtes, dans les deux thèmes. */
val Noir = Color(0xFF000000)

/** Les seules couleurs de l'application (docs/regles-interface.md, section 6). */
class Couleurs(
    val fond: Color, val surface: Color, val creux: Color, val saisie: Color, val bordure: Color, val contour: Color, val bordureChamp: Color,
    val texte: Color, val secondaire: Color, val action: Color, val actionTexte: Color, val surAction: Color, val erreur: Color,
)

val Clair = Couleurs(
    fond = Color.White, surface = Color.White, creux = Color(0xFFEDEDED), saisie = Color(0xFFCFCFCF), bordure = Color(0xFFDEDEDE), contour = Noir, bordureChamp = Color(0xFF6E6E6E),
    texte = Noir, secondaire = Color(0xFF4A4A4A), action = Noir, actionTexte = Noir, surAction = Color.White, erreur = Color(0xFFB3261E),
)
val Sombre = Couleurs(
    fond = Noir, surface = Color(0xFF1A1A1A), creux = Color(0xFF2B2B2B), saisie = Color(0xFF262626), bordure = Color(0xFF333333), contour = Color(0xFF8A8A8A), bordureChamp = Color(0xFF8A8A8A),
    texte = Color.White, secondaire = Color(0xFFC4C4C4), action = Color.White, actionTexte = Color.White, surAction = Noir, erreur = Color(0xFFF5948C),
)

val LocalCouleurs = staticCompositionLocalOf { Clair }
val couleurs @Composable get() = LocalCouleurs.current

/** Les couleurs d'une bulle envoyée : blanc sur noir en thème clair, noir sur blanc en thème sombre. */
val Couleurs.inverse get() = if (this === Clair) Sombre else Clair

@OptIn(ExperimentalTextApi::class)
private val Outfit = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { Font(R.font.outfit, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight))) },
)

object Style {
    private val base = TextStyle(fontFamily = Outfit)
    val petit = base.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val moyen = base.copy(fontSize = 15.sp, lineHeight = 21.sp)
    val normal = base.copy(fontSize = 17.sp, lineHeight = 24.sp)
    val fort = normal.copy(fontWeight = FontWeight.SemiBold)
    val moyenFort = moyen.copy(fontWeight = FontWeight.SemiBold)
    val nom = base.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium)
    val titre = base.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    val chiffres = base.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val accroche = base.copy(fontSize = 25.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold)
    val geant = base.copy(fontWeight = FontWeight.Bold)
}

object Rayon {
    val bouton = 28.dp
    val bulle = 24.dp
    val photo = 18.dp
    val coin = 5.dp
}

@Composable
fun estSombre(t: Theme) = when (t) {
    Theme.TELEPHONE -> isSystemInDarkTheme()
    Theme.CLAIR -> false
    Theme.SOMBRE -> true
}

@Composable
fun ThemeSewaSMS(sombre: Boolean, contenu: @Composable () -> Unit) {
    val c = if (sombre) Sombre else Clair
    val base = if (sombre) darkColorScheme() else lightColorScheme()
    // Aucun composant ne doit retomber sur les couleurs par défaut de Material.
    val m = base.copy(
        primary = c.action, onPrimary = c.surAction, primaryContainer = c.creux, onPrimaryContainer = c.texte,
        secondary = c.actionTexte, onSecondary = c.fond, secondaryContainer = c.creux, onSecondaryContainer = c.texte,
        background = c.fond, onBackground = c.texte, surface = c.surface, onSurface = c.texte, surfaceVariant = c.creux,
        onSurfaceVariant = c.secondaire, surfaceTint = c.surface, surfaceContainer = c.surface, surfaceContainerHigh = c.surface,
        surfaceContainerHighest = c.creux, surfaceContainerLow = c.surface, surfaceContainerLowest = c.surface,
        outline = c.bordureChamp, outlineVariant = c.bordure, error = c.erreur, onError = c.fond,
    )
    MaterialTheme(colorScheme = m) { CompositionLocalProvider(LocalCouleurs provides c, content = contenu) }
}
