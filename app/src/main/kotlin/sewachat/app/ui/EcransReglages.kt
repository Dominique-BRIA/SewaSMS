package sewachat.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sewachat.app.BuildConfig
import sewachat.app.QualiteVoix
import sewachat.app.R
import sewachat.app.Theme
import sewachat.app.Vitesse
import sewachat.app.agir
import sewachat.protocole.*
import java.util.Locale

@Composable
fun LigneChoix(texte: String, choisi: Boolean, detail: String? = null, choisir: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(choisi, role = Role.RadioButton, onClick = choisir).heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
) {
    RadioButton(choisi, null, colors = RadioButtonDefaults.colors(couleurs.actionTexte, couleurs.bordureChamp))
    Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
        Text(texte, style = Style.normal, color = couleurs.texte)
        detail?.let { Text(it, style = Style.petit, color = couleurs.secondaire) }
    }
}

@Composable
fun LigneOuvrir(titre: String, detail: String, ouvrir: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = ouvrir).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(titre, style = Style.fort, color = couleurs.texte)
        Text(detail, style = Style.petit, color = couleurs.secondaire)
    }
    Icone(R.drawable.ic_chevron_right, couleur = couleurs.secondaire)
}

// ---------------------------------------------------------------------- Paramètres

@SuppressLint("BatteryLife")
@Composable
fun EcranParametres(n: Navigation) {
    val app = application
    val contexte = LocalContext.current
    val choix by app.reglages.choix.collectAsStateWithLifecycle()
    var qualites by rememberSaveable { mutableStateOf(false) }
    val energie = remember { contexte.getSystemService(PowerManager::class.java) }
    var libre by remember { mutableStateOf(energie.isIgnoringBatteryOptimizations(contexte.packageName)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { libre = energie.isIgnoringBatteryOptimizations(contexte.packageName) }
    val parDefaut by app.parDefaut.collectAsStateWithLifecycle()
    var refus by rememberSaveable { mutableStateOf(false) }
    val choisir = choisirSewaSMS { refus = true }
    fun nb(m: Mode) = m.k + Parite.optimale(m.k, 0.03)

    Column(Modifier.fillMaxSize()) {
        Barre("Paramètres", retour = n::retour)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
            Titre("SMS du téléphone")
            Carte {
                if (parDefaut) LigneOuvrir("Application SMS du téléphone", "SewaSMS reçoit tous vos SMS. Les MMS ne s’ouvrent pas.") { ouvrirApplicationsParDefaut(contexte) }
                else LigneOuvrir(
                    "Choisir SewaSMS pour tous vos SMS",
                    if (refus) "SewaSMS n’a pas été choisi. Touchez ici pour ouvrir les réglages, puis « SMS »." else "Vos SMS actuels seront repris. Les MMS ne s’ouvrent pas.",
                ) { if (refus) ouvrirApplicationsParDefaut(contexte) else choisir() }
            }
            Titre("Entraide")
            Carte {
                val etat by donnees("") {
                    val l = entraide.liaison
                    if (!l.active) "Un proche envoie vos messages quand vous n’avez plus de crédit" else if (l.sanction?.suspend == true) "Suspendue" else "Active"
                }
                LigneOuvrir("Entraide (Sewa)", etat) { n.aller(Ecran.Entraide) }
            }
            Titre("Photos")
            Carte {
                LigneOuvrir("Qualité proposée", "${choix.qualite.libelle}, ${sms(nb(choix.qualite))}") { qualites = !qualites }
                if (qualites) Column(Modifier.selectableGroup()) {
                    for (m in Mode.entries) LigneChoix("${m.libelle}, ${sms(nb(m))}", m == choix.qualite) {
                        app.reglages.changer { it.copy(qualite = m) }
                        qualites = false
                    }
                }
                Separation()
                Interrupteur("Autoriser la version nette", "Vous pouvez changer à chaque envoi", choix.nette, Modifier.padding(horizontal = 16.dp)) { v -> app.reglages.changer { it.copy(nette = v) } }
            }
            Titre("Messages vocaux")
            Carte(Modifier.selectableGroup()) {
                QualiteVoix.entries.forEachIndexed { i, q ->
                    if (i > 0) Separation()
                    LigneChoix("${q.libelle}, environ ${sms(smsPour(q, 10))} pour 10 s", q == choix.voix) { app.reglages.changer { it.copy(voix = q) } }
                }
            }
            Titre("Thème")
            Carte(Modifier.selectableGroup()) {
                Theme.entries.forEachIndexed { i, t ->
                    if (i > 0) Separation()
                    LigneChoix(t.libelle, t == choix.theme) { app.reglages.changer { it.copy(theme = t) } }
                }
            }
            Titre("Notifications")
            Carte {
                Interrupteur("Afficher le texte des messages", "Sinon, seul le nom apparaît", choix.texteNotifie, Modifier.padding(horizontal = 16.dp)) { v -> app.reglages.changer { it.copy(texteNotifie = v) } }
            }
            Titre("Performances")
            Carte { LigneOuvrir("Mesurer les performances", "Vitesse du téléphone et qualité de la liaison SMS") { n.aller(Ecran.Performances) } }
            Titre("Arrière-plan")
            Carte {
                if (libre) Text("SewaSMS peut recevoir et envoyer quand l’écran est éteint.", Modifier.padding(16.dp), style = Style.moyen, color = couleurs.texte)
                else LigneOuvrir("Autoriser l’activité en arrière-plan", "Pour terminer les envois quand l’écran est éteint") {
                    runCatching { contexte.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${contexte.packageName}"))) }
                }
            }
            Text("SewaSMS ${BuildConfig.VERSION_NAME}\nDominique BRIA", Modifier.fillMaxWidth().padding(top = 24.dp), style = Style.petit, color = couleurs.secondaire, textAlign = TextAlign.Center)
        }
    }
}

private fun smsPour(q: QualiteVoix, secondes: Int): Int {
    val k = (secondes * q.octetsParSeconde + Moteur.SURCOUT + Transport.BINAIRE.capacite - 1) / Transport.BINAIRE.capacite
    return k + Parite.optimale(k, 0.03)
}

// ---------------------------------------------------------------------- Performances

@Composable
fun EcranPerformances(n: Navigation) {
    val app = application
    val portee = rememberCoroutineScope()
    val mesures by donnees(emptyList<Mesure>()) { base.mesures() }
    val contacts by donnees<List<Contact>?>(null) { base.contacts().filter { it.peutEcrire }.sortedBy { it.nom.lowercase() } }
    var vitesse by remember { mutableStateOf(Vitesse.lire(app.reglages.performances)) }
    var etape by remember { mutableIntStateOf(-1) }
    var echec by remember { mutableStateOf(false) }
    var choisi by rememberSaveable { mutableStateOf<String?>(null) }
    var parMode by rememberSaveable { mutableIntStateOf(10) }
    val noms = contacts.orEmpty().associate { it.numero to it.nom }

    Column(Modifier.fillMaxSize()) {
        Barre("Performances", retour = n::retour)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
            Titre("Ce téléphone")
            Carte {
                Column(Modifier.padding(16.dp)) {
                    Text("Durée de préparation d’une photo et du code de vérification. Aucun SMS n’est envoyé.", style = Style.moyen, color = couleurs.secondaire)
                    vitesse?.let { v ->
                        Spacer(Modifier.height(8.dp))
                        Mode.entries.forEachIndexed { i, m -> Valeur("Photo, qualité ${m.libelle.lowercase()}", duree(v.photos[i])) }
                        Valeur("Code de vérification", duree(v.code))
                        Text("Mesuré : ${jour(v.date).lowercase()}, ${heure(v.date)}", Modifier.padding(top = 4.dp), style = Style.petit, color = couleurs.secondaire)
                    }
                    if (echec) Text("La mesure n’a pas abouti. Fermez d’autres applications, puis réessayez.", Modifier.padding(top = 8.dp), style = Style.moyen, color = couleurs.erreur)
                    if (etape >= 0) {
                        Text("Mesure ${etape + 1} sur ${Mode.entries.size + 1}", Modifier.padding(top = 12.dp, bottom = 8.dp), style = Style.moyen, color = couleurs.texte)
                        Barre(etape, Mode.entries.size + 1)
                    } else BoutonSecond(if (vitesse == null) "Mesurer ce téléphone" else "Mesurer à nouveau", Modifier.padding(top = 12.dp)) {
                        etape = 0
                        echec = false
                        portee.launch {
                            val v = withContext(Dispatchers.Default) { runCatching { Vitesse.mesurer { etape = it } }.getOrNull() }
                            etape = -1
                            if (v == null) echec = true
                            else {
                                vitesse = v
                                app.reglages.performances = v.texte()
                            }
                        }
                    }
                }
            }

            Titre("Liaison avec un contact")
            val active = mesures.firstOrNull { it.sortant && it.active }
            if (active != null) Carte { MesureActive(active, noms[active.numero] ?: active.numero) }
            else Carte {
                Column(Modifier.padding(vertical = 16.dp)) {
                    Text(
                        "Envoie des SMS numérotés par les trois modes d’envoi, puis reçoit un bilan. L’autre téléphone doit être allumé et avoir SewaSMS. Le bilan lui coûte 3 SMS au plus.",
                        Modifier.padding(horizontal = 16.dp), style = Style.moyen, color = couleurs.secondaire,
                    )
                    val liste = contacts
                    if (liste != null && liste.isEmpty()) Text("Écrivez d’abord à un contact. Il apparaîtra ici dès que son téléphone aura répondu.", Modifier.padding(16.dp), style = Style.normal, color = couleurs.texte)
                    else if (liste != null) {
                        val numero = choisi ?: liste.first().numero
                        Text("Contact", Modifier.padding(start = 16.dp, top = 12.dp), style = Style.moyenFort, color = couleurs.texte)
                        Column(Modifier.selectableGroup()) { for (c in liste) LigneChoix(c.nom, c.numero == numero) { choisi = c.numero } }
                        Text("SMS par mode", Modifier.padding(start = 16.dp, top = 8.dp), style = Style.moyenFort, color = couleurs.texte)
                        Row(Modifier.selectableGroup()) {
                            for (x in listOf(10, 25, 50)) Row(
                                Modifier.weight(1f).selectable(x == parMode, role = Role.RadioButton) { parMode = x }.heightIn(min = 48.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(x == parMode, null, colors = RadioButtonDefaults.colors(couleurs.actionTexte, couleurs.bordureChamp))
                                Text("$x", Modifier.padding(start = 8.dp), style = Style.normal, color = couleurs.texte)
                            }
                        }
                        BoutonPrincipal("Envoyer ${sms(parMode * 3)}", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), R.drawable.ic_send_horizontal) { app.agir { moteur.mesurer(numero, parMode) } }
                        Text("Durée : ${dureeEnvoi(parMode * 3)}, puis quelques minutes pour le bilan.", Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), style = Style.petit, color = couleurs.secondaire)
                    }
                }
            }

            val finies = mesures.filter { it != active }
            if (finies.isNotEmpty()) Titre("Résultats")
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { for (m in finies.take(20)) Carte { Resultat(m, noms[m.numero] ?: m.numero) } }
        }
    }
}

@Composable
private fun Valeur(nom: String, valeur: String) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Text(nom, Modifier.weight(1f), style = Style.moyen, color = couleurs.texte)
    Text(valeur, style = Style.moyenFort, color = couleurs.texte)
}

@Composable
private fun MesureActive(m: Mesure, nom: String) {
    val app = application
    Column(Modifier.padding(16.dp)) {
        Text("Vers $nom", style = Style.fort, color = couleurs.texte)
        if (m.etat == EtatMesure.ENVOI) {
            Text("${m.prochain} SMS sur ${m.total}", Modifier.padding(vertical = 8.dp), style = Style.moyen, color = couleurs.texte)
            Barre(m.prochain, m.total)
        } else Text("Tous les SMS sont partis. En attente du bilan de l’autre téléphone, quelques minutes.", Modifier.padding(top = 8.dp), style = Style.moyen, color = couleurs.texte)
        BoutonLien("Arrêter la mesure") { app.agir { moteur.annulerMesure(m.id) } }
    }
}

private fun secondes(s: Int) = if (s < 60) "$s s" else duree(s * 1000L)

private fun pourcent(x: Double) = String.format(Locale.FRANCE, "%.0f %%", x * 100)

@Composable
private fun Resultat(m: Mesure, nom: String) {
    val app = application
    val contexte = LocalContext.current
    Column(Modifier.padding(16.dp)) {
        Text(if (m.sortant) "Vers $nom" else "Depuis $nom", style = Style.fort, color = couleurs.texte)
        Text("${jour(m.date)}, ${heure(m.date)}. ${m.parMode} SMS par mode.", style = Style.petit, color = couleurs.secondaire)
        val b = m.bilan
        if (b == null) {
            Text(
                when (m.etat) {
                    EtatMesure.RECEPTION -> "Mesure en cours, ${sms(m.prochain)} reçus."
                    EtatMesure.SANS_REPONSE -> "Aucun bilan reçu. Vérifiez que l’autre téléphone est allumé, puis recommencez."
                    EtatMesure.ECHEC -> "Le réseau a refusé les SMS. Vérifiez votre crédit, puis recommencez."
                    else -> "Mesure arrêtée."
                },
                Modifier.padding(top = 8.dp), style = Style.moyen, color = couleurs.texte,
            )
            return@Column
        }
        for (t in Transport.entries) {
            val l = b.lignes[t.ordinal]
            Column(Modifier.padding(top = 12.dp)) {
                Text(t.libelle + if (t == b.conseille) ", conseillé" else "", style = Style.moyenFort, color = couleurs.texte)
                if (l.recus == 0) Text("Aucun SMS reçu : ce mode ne passe pas.", style = Style.moyen, color = couleurs.texte)
                else {
                    Valeur("Reçus intacts", "${l.intacts} sur ${b.parMode}")
                    Valeur("Pertes", pourcent(b.pertes(t)))
                    Valeur("Délai moyen", secondes(l.delaiMoyen))
                    Valeur("Délai le plus long", secondes(l.delaiMax))
                    if (l.rafaleMax > 1) Valeur("Pertes à la suite", "${l.rafaleMax}")
                    if (l.recus > l.intacts) Valeur("Modifiés en route", "${l.recus - l.intacts}")
                    if (l.desordre > 0) Valeur("Arrivés en désordre", "${l.desordre}")
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (m.sortant && m.prochain > 0) Valeur("Envoi d’un SMS, en moyenne", duree(m.dureeEnvoi / m.prochain))
        Text("Les délais dépendent de l’heure des deux téléphones.", Modifier.padding(top = 8.dp), style = Style.petit, color = couleurs.secondaire)
        if (b.conseille == null) Text("Aucun mode ne passe assez bien. Recommencez à un autre moment ou depuis un autre endroit.", Modifier.padding(top = 8.dp), style = Style.moyen, color = couleurs.texte)
        val contact by donnees(null, m.numero) { base.contact(m.numero) }
        b.conseille?.let { t ->
            if (m.sortant && contact != null) {
                if (contact?.transport == t) Text("Ce contact utilise déjà le mode ${t.libelle}.", Modifier.padding(top = 8.dp), style = Style.moyen, color = couleurs.texte)
                else BoutonSecond("Utiliser le mode ${t.libelle}", Modifier.padding(top = 12.dp)) { app.agir { moteur.choisirTransport(m.numero, t, b.pertes(t)) } }
            }
        }
        BoutonLien("Partager le résultat", icone = R.drawable.ic_share_2) {
            contexte.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, rapport(m, b)), null))
        }
    }
}

/** Sans nom ni numéro : le résultat peut être partagé tel quel. */
private fun rapport(m: Mesure, b: Bilan) = buildString {
    appendLine("SewaSMS ${BuildConfig.VERSION_NAME}, mesure du ${jour(m.date).lowercase()} à ${heure(m.date)}, ${b.parMode} SMS par mode")
    for (t in Transport.entries) {
        val l = b.lignes[t.ordinal]
        appendLine("${t.libelle} : ${l.intacts} intacts, ${l.recus} reçus, pertes ${pourcent(b.pertes(t))}, délai moyen ${l.delaiMoyen} s, délai max ${l.delaiMax} s, pertes à la suite ${l.rafaleMax}, désordre ${l.desordre}")
    }
    if (m.sortant && m.prochain > 0) appendLine("Envoi d’un SMS : ${duree(m.dureeEnvoi / m.prochain)} en moyenne")
    append("Mode conseillé : ${b.conseille?.libelle ?: "aucun"}")
}
