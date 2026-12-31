package sewachat.app.ui

import android.net.Uri
import androidx.compose.runtime.mutableStateListOf

sealed interface Ecran {
    data object Conversations : Ecran
    /** [texte] : déjà écrit dans la zone de saisie, jamais envoyé seul. */
    data class Conversation(val numero: String, val texte: String = "") : Ecran
    data class EnvoiPhoto(val numero: String, val uri: Uri) : Ecran
    data object NouveauMessage : Ecran
    data class Fiche(val numero: String) : Ecran
    data class Verification(val numero: String) : Ecran
    data class PleinEcran(val idMessage: Long) : Ecran
    data object Parametres : Ecran
    data object Performances : Ecran
    data object Entraide : Ecran
    data object VerifierNumero : Ecran
    data object Aider : Ecran
    data object SmsOfferts : Ecran
    data object Famille : Ecran
    data object Contester : Ecran
    /** [idMessage] : le message en cause, ou null pour le dernier reçu. */
    data class Signaler(val numero: String, val idMessage: Long? = null) : Ecran
}

/** La pile des écrans. Elle survit à une rotation du téléphone. */
class Navigation {
    val pile = mutableStateListOf<Ecran>(Ecran.Conversations)

    fun aller(e: Ecran) { if (pile.last() != e) pile += e }
    fun retour() { if (pile.size > 1) pile.removeAt(pile.lastIndex) }
    fun remplacer(e: Ecran) {
        pile.removeAt(pile.lastIndex)
        pile += e
    }
    fun accueil(e: Ecran? = null) {
        while (pile.size > 1) pile.removeAt(pile.lastIndex)
        e?.let { pile += it }
    }
}
