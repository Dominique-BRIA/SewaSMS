package sewachat.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sewachat.app.EtapeVerification
import sewachat.app.R
import sewachat.app.Repertoire
import sewachat.app.agir
import sewachat.liaison.Aide
import sewachat.liaison.Sanction
import sewachat.protocole.Contact
import sewachat.protocole.Entraide
import sewachat.protocole.Genre
import sewachat.protocole.Message
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

/** Ce que les écrans montrent de l'entraide. */
private class Vue(val active: Boolean, val numero: String?, val aide: Aide, val limite: Int, val limiteMax: Int, val sanction: Sanction?, val reponse: String?, val offerts: List<Pair<Long, Int>>, val famille: Int)

@Composable
private fun vue(): Vue? {
    val v by donnees<Vue?>(null) {
        val l = entraide.liaison
        Vue(l.active, l.numero, l.aide, minOf(l.limite, l.limiteMax), l.limiteMax, l.sanction, l.reponse, l.offerts(7), proches(this).count { it.dedans })
    }
    return v
}

/** Un écran : barre, contenu qui défile, puis une action toujours visible en bas. */
@Composable
private fun Page(titre: String, sousTitre: String? = null, retour: () -> Unit, bas: (@Composable ColumnScope.() -> Unit)? = null, contenu: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().imePadding()) {
    Barre(titre, sousTitre, retour)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp).then(if (bas == null) Modifier.navigationBarsPadding() else Modifier), content = contenu)
    if (bas != null) Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, content = bas)
}

@Composable
private fun Note(texte: String) = Text(texte, Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp), style = Style.petit, color = couleurs.secondaire)

@Composable
private fun Mention(texte: String) = Text(texte, Modifier.fillMaxWidth().padding(top = 8.dp), style = Style.petit, color = couleurs.secondaire, textAlign = TextAlign.Center)

@Composable
private fun Point(@DrawableRes icone: Int, debut: String, suite: String) = Row(Modifier.padding(top = 20.dp)) {
    Icone(icone, 24.dp)
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(debut) }
            append(" $suite")
        },
        Modifier.padding(start = 14.dp), style = Style.moyen, color = couleurs.texte,
    )
}

@Composable
private fun LigneIcone(@DrawableRes icone: Int, texte: String) = Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Icone(icone)
    Text(texte, Modifier.padding(start = 12.dp), style = Style.moyen, color = couleurs.texte)
}

private fun dateLongue(t: Long): String = SimpleDateFormat("d MMMM", Locale.FRANCE).format(Date(t)).replace(Regex("^1 "), "1er ")

private val Aide.libelle
    get() = when (this) {
        Aide.NON -> "Personne"
        Aide.FAMILLE -> "Ma famille (Ma Sewa) seulement"
        Aide.TOUS -> "Tout le monde"
    }

// ---------------------------------------------------------------------- Accueil

@Composable
fun EcranEntraide(n: Navigation) {
    val app = application
    val v = vue()
    LaunchedEffect(v?.active) { if (v?.active == true) app.entraide.demander { app.entraide.liaison.lireEtat() } }
    when {
        v == null -> Page("Entraide", retour = n::retour) {}
        !v.active -> Presentation(n)
        v.sanction?.suspend == true -> Suspendue(n, v.sanction)
        else -> Accueil(n, v)
    }
}

@Composable
private fun Presentation(n: Navigation) = Page("Entraide", retour = n::retour, bas = {
    BoutonPrincipal("Activer l’entraide", Modifier.fillMaxWidth()) { n.aller(Ecran.VerifierNumero) }
    Mention("Votre numéro sera vérifié : 1 SMS de votre forfait.")
}) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) {
        Text("Plus de crédit SMS ? Un proche envoie pour vous.", Modifier.semantics { heading() }, style = Style.accroche, color = couleurs.texte)
        Text(
            "Quand votre message ne peut pas partir, le téléphone d’un membre de votre famille (Sewa) l’envoie à votre place. Seul le destinataire peut le lire.",
            Modifier.padding(top = 12.dp), style = Style.normal, color = couleurs.secondaire,
        )
        Point(R.drawable.ic_users, "Votre famille (Sewa) d’abord.", "Les contacts à qui vous avez déjà écrit, et qui ont aussi votre numéro.")
        Point(R.drawable.ic_hand_heart, "Des volontaires ensuite,", "seulement si votre famille (Sewa) ne peut pas. Leur téléphone utilise le numéro du destinataire, sans le leur montrer.")
        Point(R.drawable.ic_wifi, "Internet est nécessaire", "pour demander de l’aide, jamais pour recevoir.")
    }
}

@Composable
private fun Accueil(n: Navigation, v: Vue) {
    val app = application
    var quitter by remember { mutableStateOf(false) }
    Page("Entraide", retour = n::retour, bas = { BoutonLien("Ne plus utiliser l’entraide", couleur = couleurs.erreur, souligne = false) { quitter = true } }) {
        v.sanction?.let { Bandeau(R.drawable.ic_circle_alert, "Avertissement : ${it.raison}") }
        v.reponse?.let {
            Titre("Réponse à votre message")
            Carte { Text(it, Modifier.padding(16.dp), style = Style.moyen, color = couleurs.texte) }
        }
        Titre("Demander")
        Carte { LigneOuvrir("Ma famille (Ma Sewa)", if (v.famille == 1) "1 personne" else "${v.famille} personnes") { n.aller(Ecran.Famille) } }
        Note("Si un message ne peut pas partir, touchez « Demander à l’entraide » sous ce message.")
        Titre("Aider")
        Carte {
            LigneOuvrir("Aider les autres", if (v.aide == Aide.NON) "Désactivé" else "${v.aide.libelle}, ${sms(v.limite)} par jour") { n.aller(Ecran.Aider) }
            Separation()
            LigneOuvrir("SMS offerts", "${v.offerts.first().second} aujourd’hui") { n.aller(Ecran.SmsOfferts) }
        }
        Titre("Mon numéro")
        Carte {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Repertoire.afficher(v.numero.orEmpty()), style = Style.fort, color = couleurs.texte)
                    Text("Vérifié", style = Style.petit, color = couleurs.secondaire)
                }
                Icone(R.drawable.ic_shield_check, 24.dp)
            }
        }
    }
    if (quitter) Confirmation(
        "Ne plus utiliser l’entraide", "Vous ne pourrez plus demander d’aide, et votre téléphone n’enverra plus rien pour les autres. Vos messages restent sur ce téléphone.",
        "Arrêter", "Garder", { quitter = false },
    ) { app.entraide.quitter() }
}

// ---------------------------------------------------------------------- Vérification du numéro

@Composable
fun EcranVerifierNumero(n: Navigation) {
    val app = application
    val etat by app.entraide.verification.collectAsStateWithLifecycle()
    var numero by rememberSaveable { mutableStateOf("+237 ") }
    val v = vue()
    // Le numéro est vérifié : l'accueil de l'entraide remplace cet écran.
    LaunchedEffect(v?.active) { if (v?.active == true) n.retour() }
    val enCours = etat.etape != EtapeVerification.AUCUNE
    Page("Entraide", retour = n::retour, bas = {
        BoutonPrincipal(if (enCours) "Vérification en cours" else "Vérifier mon numéro", Modifier.fillMaxWidth(), actif = !enCours && numero.count { it.isDigit() } >= 9) { app.entraide.verifier(numero) }
        Mention("1 SMS de votre forfait, une seule fois.")
    }) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) {
            Text("Votre numéro", Modifier.semantics { heading() }, style = Style.titre, color = couleurs.texte)
            Text("SewaSMS envoie un SMS à votre propre numéro, puis vérifie qu’il arrive bien sur ce téléphone.", Modifier.padding(top = 8.dp, bottom = 16.dp), style = Style.normal, color = couleurs.secondaire)
            Champ(numero, "Votre numéro", clavier = KeyboardOptions(keyboardType = KeyboardType.Phone)) {
                if (!enCours && it.length <= 20) {
                    numero = it
                    app.entraide.oublierErreur()
                }
            }
            etat.erreur?.let { Text(it, Modifier.padding(top = 16.dp), style = Style.moyen, color = couleurs.erreur) }
            if (enCours) {
                Spacer(Modifier.height(16.dp))
                if (etat.etape == EtapeVerification.DEMANDE) EtapeLigne(R.drawable.ic_clock, "Envoi du SMS")
                else {
                    EtapeLigne(R.drawable.ic_check, "SMS envoyé")
                    EtapeLigne(R.drawable.ic_clock, "En attente de son arrivée")
                }
                Text("Vous n’avez rien à recopier. Cela prend en général moins d’une minute.", Modifier.padding(top = 8.dp), style = Style.moyen, color = couleurs.secondaire)
            }
        }
    }
}

@Composable
private fun EtapeLigne(@DrawableRes icone: Int, texte: String) = Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Icone(icone, 24.dp)
    Text(texte, Modifier.padding(start = 14.dp), style = Style.normal, color = couleurs.texte)
}

// ---------------------------------------------------------------------- Aider

@Composable
fun EcranAider(n: Navigation) {
    val app = application
    val contexte = LocalContext.current
    val v = vue()
    val parDefaut by app.parDefaut.collectAsStateWithLifecycle()
    var refus by rememberSaveable { mutableStateOf(false) }
    val choisir = choisirSewaSMS { refus = true }
    Page("Aider les autres", retour = n::retour) {
        if (v == null) return@Page
        var limite by remember(v.limite) { mutableFloatStateOf(v.limite.toFloat()) }
        Titre("Qui voulez-vous aider ?")
        Carte(Modifier.selectableGroup()) {
            for (a in Aide.entries) {
                if (a.ordinal > 0) Separation()
                LigneChoix(a.libelle, a == v.aide, if (a == Aide.TOUS) "Aussi des personnes que vous ne connaissez pas" else null) { app.agir { entraide.aider(a, limite.toInt()) } }
            }
        }
        Titre("SMS offerts par jour")
        Carte {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(sms(limite.toInt()), Modifier.weight(1f), style = Style.chiffres, color = couleurs.texte)
                    Text("${v.limiteMax} au plus", style = Style.petit, color = couleurs.secondaire)
                }
                Slider(
                    limite, { limite = Math.round(it).toFloat() }, Modifier.semantics { contentDescription = "SMS offerts par jour" }, valueRange = 1f..v.limiteMax.toFloat(),
                    onValueChangeFinished = { app.agir { entraide.aider(v.aide, limite.toInt()) } },
                    colors = SliderDefaults.colors(thumbColor = couleurs.action, activeTrackColor = couleurs.action, inactiveTrackColor = couleurs.bordure),
                )
            }
        }
        Note("Les SMS partent de votre forfait, et le destinataire voit votre numéro. SewaSMS s’arrête aussi après ${Entraide.TOTAL_PAR_JOUR} SMS dans la journée, les vôtres compris.")
        Titre("Téléphone")
        Carte {
            if (parDefaut) LigneIcone(R.drawable.ic_check, "SewaSMS est l’application SMS de ce téléphone.")
            else LigneOuvrir(
                "Choisir SewaSMS pour tous vos SMS",
                if (refus) "SewaSMS n’a pas été choisi. Touchez ici pour ouvrir les réglages, puis « SMS »." else "Sans ce choix, votre téléphone n’aidera personne.",
            ) { if (refus) ouvrirApplicationsParDefaut(contexte) else choisir() }
        }
        Note("C’est nécessaire pour aider. Sinon, le téléphone garderait une copie de ces SMS dans votre autre application.")
    }
}

@Composable
fun EcranSmsOfferts(n: Navigation) = Page("SMS offerts", retour = n::retour) {
    val v = vue() ?: return@Page
    val aujourdhui = v.offerts.first().second
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$aujourdhui", style = Style.geant.copy(fontSize = 72.sp, lineHeight = 80.sp), color = couleurs.texte)
        Text("SMS offerts aujourd’hui, sur ${v.limite}", Modifier.padding(bottom = 16.dp), style = Style.normal, color = couleurs.texte)
        Barre(minOf(aujourdhui, v.limite), v.limite)
    }
    Titre("Les jours précédents")
    Carte {
        v.offerts.drop(1).forEachIndexed { i, (date, nombre) ->
            if (i > 0) Separation()
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(jour(date), Modifier.weight(1f), style = Style.normal, color = couleurs.texte)
                Text(sms(nombre), style = Style.fort, color = couleurs.texte)
            }
        }
    }
    Note("Vous ne voyez ni les noms, ni les numéros, ni les messages des personnes aidées.")
}

// ---------------------------------------------------------------------- Famille

/** [dedans] : chacun a le numéro de l'autre. */
private class Proche(val contact: Contact, val dedans: Boolean, val active: Boolean)

private fun proches(app: sewachat.app.App): List<Proche> {
    val membres = app.entraide.liaison.famille.associateBy { it.cle }
    return app.base.contacts().filter { it.peutEcrire && it.clePublique != null && app.entraide.estProche(it.numero) }
        .map { c -> membres[Base64.getEncoder().encodeToString(c.clePublique)].let { Proche(c, it?.reciproque == true, it?.active == true) } }
        .sortedWith(compareBy({ !it.dedans }, { it.contact.nom.lowercase() }))
}

@Composable
fun EcranFamille(n: Navigation) {
    val app = application
    val famille by donnees<Pair<List<Proche>, List<Contact>>?>(null) { proches(this) to base.contacts().filter { it.numero in entraide.retires && it.clePublique != null } }
    var retirer by remember { mutableStateOf<Contact?>(null) }
    LaunchedEffect(Unit) { app.entraide.liaison.relireFamille() }
    val (proches, retires) = famille ?: return Page("Ma famille (Ma Sewa)", retour = n::retour) {}
    val nombre = proches.count { it.dedans }
    Page("Ma famille (Ma Sewa)", if (nombre == 1) "1 personne" else "$nombre personnes", n::retour) {
        Spacer(Modifier.height(8.dp))
        for (p in proches) LigneFamille(
            p.contact, if (!p.dedans) "Ne vous a pas encore dans sa famille (Sewa)" else if (p.active) "Peut vous aider" else "Peut recevoir vos messages", "Retirer de ma famille (Ma Sewa)", true,
        ) { retirer = p.contact }
        Text(
            "Pour ajouter quelqu’un, enregistrez son numéro et écrivez-lui avec SewaSMS. Cette personne doit aussi avoir le vôtre dans ses contacts.",
            Modifier.padding(20.dp), style = Style.petit, color = couleurs.secondaire,
        )
        if (retires.isNotEmpty()) {
            Titre("Retirés par vous")
            for (c in retires) LigneFamille(c, "Ne fait plus partie de votre famille (Sewa)", "Remettre dans ma famille (Ma Sewa)", false) { app.agir { entraide.remettre(c) } }
        }
    }
    retirer?.let { c ->
        Confirmation(
            "Retirer ${prenom(c.nom)}", "Vous ne pourrez plus vous aider l’un l’autre. Vous pourrez toujours vous écrire avec votre forfait. ${prenom(c.nom)} n’en sera pas averti.", "Retirer", "Garder", { retirer = null },
        ) { app.agir { entraide.retirer(c) } }
    }
}

@Composable
private fun LigneFamille(c: Contact, detail: String, choix: String, efface: Boolean, action: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(c.numero, 52.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(c.nom, style = Style.nom, color = couleurs.texte, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = Style.petit, color = couleurs.secondaire)
        }
        Box {
            BoutonIcone(R.drawable.ic_ellipsis_vertical, "Options pour ${c.nom}") { menu = true }
            DropdownMenu(menu, { menu = false }, containerColor = couleurs.surface) {
                DropdownMenuItem({ Text(choix, style = Style.normal, color = if (efface) couleurs.erreur else couleurs.texte) }, {
                    menu = false
                    action()
                })
            }
        }
    }
}

// ---------------------------------------------------------------------- Signaler

private class EnCause(val contact: Contact?, val message: Message?)

@Composable
fun EcranSignaler(n: Navigation, numero: String, idMessage: Long?) {
    val app = application
    val portee = rememberCoroutineScope()
    val cause by donnees<EnCause?>(null, numero, idMessage) {
        val m = if (!entraide.liaison.active) null else if (idMessage != null) base.message(idMessage) else base.messages(numero).takeLast(100).lastOrNull { it.recu && moteur.preuve(it.id) != null }
        EnCause(base.contact(numero), m)
    }
    var motif by rememberSaveable { mutableStateOf<String?>(null) }
    var joindre by rememberSaveable { mutableStateOf(true) }
    var bloquer by rememberSaveable { mutableStateOf(true) }
    var enCours by remember { mutableStateOf(false) }
    var erreur by remember { mutableStateOf<String?>(null) }
    val c = cause?.contact ?: return Page("Signaler", retour = n::retour) {}
    val m = cause?.message
    val qui = prenom(c.nom)
    // Sans message passé par l'entraide, il n'y a rien à examiner : il reste le blocage.
    if (m == null) return Page("Signaler $qui", retour = n::retour, bas = {
        if (!c.bloque) BoutonPrincipal("Bloquer $qui", Modifier.fillMaxWidth()) {
            app.agir { moteur.bloquer(numero, true) }
            n.retour()
        }
    }) {
        Text(
            "Seul un message reçu grâce à l’entraide ou par Internet peut être signalé, et vous n’en avez aucun ${avec("de", qui)}." +
                if (c.bloque) " Ce contact est déjà bloqué." else " Vous pouvez bloquer ce contact : ses messages n’arriveront plus sur ce téléphone.",
            Modifier.padding(20.dp), style = Style.normal, color = couleurs.texte,
        )
    }
    Page("Signaler $qui", retour = n::retour, bas = {
        erreur?.let { Text(it, Modifier.fillMaxWidth().padding(bottom = 12.dp), style = Style.moyen, color = couleurs.erreur) }
        BoutonPrincipal(if (enCours) "Envoi en cours" else "Envoyer le signalement", Modifier.fillMaxWidth(), actif = motif != null && !enCours) {
            enCours = true
            erreur = null
            portee.launch {
                erreur = app.entraide.demander {
                    app.entraide.liaison.signaler(c.clePublique!!, motif!!, if (joindre) app.moteur.preuve(m.id) else null)
                    if (bloquer) app.moteur.bloquer(numero, true)
                }
                enCours = false
                if (erreur == null) n.retour()
            }
        }
        Mention("$qui ne saura pas qui l’a signalé.")
    }) {
        Titre("Pourquoi ?")
        Carte(Modifier.selectableGroup()) {
            listOf("INDESIRABLE" to "Message indésirable", "MENACE" to "Menace ou insulte", "ESCROQUERIE" to "Escroquerie", "AUTRE" to "Autre raison").forEachIndexed { i, (code, texte) ->
                if (i > 0) Separation()
                LigneChoix(texte, motif == code) { motif = code }
            }
        }
        Titre("Message en cause")
        Carte {
            Text(
                when (m.genre) { Genre.TEXTE -> "« ${m.texte} »"; Genre.IMAGE -> "Photo reçue ${jour(m.date).lowercase()}"; Genre.VOIX -> "Message vocal reçu ${jour(m.date).lowercase()}" },
                Modifier.padding(16.dp), style = Style.moyen, color = couleurs.texte, maxLines = 6, overflow = TextOverflow.Ellipsis,
            )
            Separation()
            Interrupteur("Joindre ce message", "Il aide à décider. Rien d’autre ne sera transmis", joindre, Modifier.padding(horizontal = 16.dp)) { joindre = it }
        }
        Titre("Sur ce téléphone")
        Carte { Interrupteur("Bloquer $qui", "Vous ne recevrez plus ses messages", bloquer, Modifier.padding(horizontal = 16.dp)) { bloquer = it } }
    }
}

// ---------------------------------------------------------------------- Sanction

@Composable
private fun Suspendue(n: Navigation, s: Sanction) = Page("Entraide", retour = n::retour, bas = if (s.contestee) null else ({
    BoutonPrincipal("Contester", Modifier.fillMaxWidth()) { n.aller(Ecran.Contester) }
    Mention("Une seule fois, avec vos mots.")
})) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icone(R.drawable.ic_circle_pause, 48.dp)
        Text(
            s.fin?.let { "Entraide suspendue jusqu’au ${dateLongue(it)}" } ?: "Entraide bloquée", Modifier.padding(top = 16.dp).semantics { heading() },
            style = Style.titre, color = couleurs.texte, textAlign = TextAlign.Center,
        )
        Text(
            if (s.type == "PROVISOIRE") "Plusieurs personnes ont signalé vos messages. Une personne va examiner la situation." else s.raison,
            Modifier.padding(top = 8.dp), style = Style.normal, color = couleurs.secondaire, textAlign = TextAlign.Center,
        )
    }
    if (s.contestee) {
        Titre(if (s.reponse == null) "Votre message" else "Réponse")
        Carte { Text(s.reponse ?: "Il a été envoyé. La réponse apparaîtra ici.", Modifier.padding(16.dp), style = Style.moyen, color = couleurs.texte) }
    }
    Titre("Vous pouvez toujours")
    Carte {
        LigneIcone(R.drawable.ic_check, "Écrire, et envoyer photos et messages vocaux avec votre forfait")
        LigneIcone(R.drawable.ic_check, "Recevoir tous vos messages")
    }
    Titre("En attendant, vous ne pouvez pas")
    Carte {
        LigneIcone(R.drawable.ic_x, "Demander à l’entraide, ni envoyer par Internet")
        LigneIcone(R.drawable.ic_x, "Aider les autres")
    }
}

@Composable
fun EcranContester(n: Navigation) {
    val app = application
    val portee = rememberCoroutineScope()
    var texte by rememberSaveable { mutableStateOf("") }
    var enCours by remember { mutableStateOf(false) }
    var erreur by remember { mutableStateOf<String?>(null) }
    Page("Contester", retour = n::retour, bas = {
        BoutonPrincipal(if (enCours) "Envoi en cours" else "Envoyer", Modifier.fillMaxWidth(), actif = texte.isNotBlank() && !enCours) {
            enCours = true
            portee.launch {
                erreur = app.entraide.demander { app.entraide.liaison.sanction?.let { app.entraide.liaison.contester(it.id, texte.trim()) } }
                enCours = false
                if (erreur == null) n.retour()
            }
        }
    }) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) {
            Text("Expliquez ce qui s’est passé", Modifier.semantics { heading() }, style = Style.titre, color = couleurs.texte)
            Text("Une personne lira votre message et vous répondra ici.", Modifier.padding(top = 8.dp, bottom = 16.dp), style = Style.normal, color = couleurs.secondaire)
            val forme = RoundedCornerShape(Rayon.bulle)
            BasicTextField(
                texte, { if (it.length <= 1000) texte = it },
                Modifier.fillMaxWidth().heightIn(min = 180.dp).background(couleurs.surface, forme).border(1.dp, couleurs.contour, forme).padding(18.dp).semantics { contentDescription = "Votre message" },
                textStyle = Style.normal.copy(color = couleurs.texte), cursorBrush = SolidColor(couleurs.actionTexte), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            Text("${texte.length} sur 1000", Modifier.fillMaxWidth().padding(top = 8.dp), style = Style.petit, color = couleurs.secondaire, textAlign = TextAlign.End)
            erreur?.let { Text(it, Modifier.padding(top = 12.dp), style = Style.moyen, color = couleurs.erreur) }
        }
    }
}
