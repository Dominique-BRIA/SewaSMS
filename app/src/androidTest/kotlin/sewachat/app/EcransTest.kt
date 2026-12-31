package sewachat.app

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import sewachat.app.ui.Ecran
import sewachat.codec.Codec
import sewachat.codec.CodecVoix
import sewachat.protocole.*
import java.io.File

/** Parcourt l'application avec des données fictives et photographie chaque écran. */
class EcransTest {
    private val ecran = createAndroidComposeRule<MainActivity>()

    @get:Rule val regles: RuleChain = RuleChain.outerRule(
        GrantPermissionRule.grant(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS, Manifest.permission.RECORD_AUDIO),
    ).around(ecran)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as App
    private val photo: Bitmap = instrumentation.context.assets.open("perroquets.png").use { BitmapFactory.decodeStream(it) }
    private val estelle = "+237699000001"
    private val junior = "+237677000002"
    private val maman = "+237655000003"
    private val paul = "+237690000004"
    private val aline = "+237650000005"
    private var theme = "clair"
    private val entraide get() = app.getSharedPreferences("entraide", android.content.Context.MODE_PRIVATE)

    private fun vider() {
        for (t in listOf("contact", "message", "transfert", "fragment", "controle", "mesure", "releve", "relais", "envoi")) app.base.writableDatabase.delete(t, null, null)
        entraide.edit().clear().commit()
        app.entraide.avis.value = null
        app.change()
    }

    private fun cle(n: Int) = Cles(ByteArray(32) { (it + n).toByte() }).publique

    @Before fun remplir() {
        // Jamais le vrai serveur : une adresse où personne ne répond.
        Coordination.adresse = "http://127.0.0.1:9"
        vider()
        app.entraide.repertoireEssai = setOf(estelle, junior, maman)
        app.entraide.relireRepertoire()
        val t = System.currentTimeMillis()
        val b = app.base
        b.enregistrer(Contact(estelle, "Estelle Fotso", EtatContact.VERIFIE, clePublique = cle(1)))
        b.enregistrer(Contact(junior, "Junior Mbarga", EtatContact.NON_VERIFIE, clePublique = cle(2)))
        b.enregistrer(Contact(maman, "Maman", EtatContact.NON_VERIFIE, clePublique = cle(3), attestation = ByteArray(20)))
        // Paul et Aline n'ont pas SewaSMS, ou pas encore répondu.
        b.enregistrer(Contact(paul, "Paul Essomba", EtatContact.ATTENTE, dateCle = t, nbCles = 1))
        b.enregistrer(Contact("MTN", "MTN", EtatContact.NOUVEAU))
        b.enregistrer(Contact("8787", "8787", EtatContact.NOUVEAU))
        b.enregistrer(Contact(aline, "Aline Ngo", EtatContact.ATTENTE, dateCle = t - 86_400_000, nbCles = 3))
        val apercu = b.ecrireImage(Codec.encoder(photo, 1005)!!)
        fun texte(n: String, recu: Boolean, s: String, age: Int, e: EtatMessage = if (recu) EtatMessage.ARRIVE else EtatMessage.RECU, lu: Boolean = true) =
            b.ajouter(Message(numero = n, recu = recu, genre = Genre.TEXTE, texte = s, etat = e, date = t - age * 60_000L, lu = lu))
        texte(estelle, false, "Tu es bien arrivée à Kribi ?", 1500)
        texte(estelle, true, "Oui, ce matin. Il n’y a pas d’Internet ici, mais je t’envoie une photo.", 42)
        b.ajouter(Message(numero = estelle, recu = true, genre = Genre.IMAGE, image = apercu, mode = Mode.APERCU, modeMax = Mode.NORMALE, etat = EtatMessage.ARRIVE, date = t - 40 * 60_000L))
        fun voix(n: String, recu: Boolean, secondes: Int, age: Int, lu: Boolean = true) = CodecVoix.encoder(voixDEssai(secondes), 4, 128, 19, 8173)!!.let { o ->
            b.ajouter(Message(numero = n, recu = recu, genre = Genre.VOIX, image = b.ecrireImage(o), duree = Voix.duree(o)!!, etat = if (recu) EtatMessage.ARRIVE else EtatMessage.RECU, date = t - age * 60_000L, lu = lu))
        }
        voix(estelle, true, 7, 39)
        texte(estelle, false, "Superbe. Garde-la bien.", 38)
        texte(junior, true, "On se retrouve à 15 h devant la gare", 12, lu = false)
        texte(junior, true, "Prends le chargeur", 11, lu = false)
        texte(maman, false, "Je passe dimanche", 1600, EtatMessage.NON_CONFIRME)
        voix(maman, true, 24, 1500, lu = false)
        texte(paul, false, "Bonjour Paul, c’est mon nouveau numéro", 1, EtatMessage.ENVOYE)
        texte(aline, false, "Tu as le bus de 17 h ?", 1700, EtatMessage.NON_ENVOYE)
        texte("MTN", true, "Votre forfait SMS expire demain.", 3000)
        texte("8787", true, "Répondez OUI pour confirmer.", 3100)
        app.reglages.performances = null
        app.reglages.propositionReportee = 0
        app.version.value++
    }

    @After fun nettoyer() {
        Enregistreur.simulation = null
        app.dictee.abandonner()
        vider()
        app.reglages.changer { it.copy(theme = Theme.TELEPHONE) }
        ecran.runOnUiThread { app.navigation.accueil() }
    }

    private fun aller(e: Ecran) {
        ecran.runOnUiThread {
            app.navigation.accueil()
            if (e != Ecran.Conversations) app.navigation.aller(e)
        }
        ecran.waitForIdle()
    }

    private fun attendre(texte: String, secondes: Int = 15) {
        ecran.waitUntil(secondes * 1000L) { ecran.onAllNodesWithText(texte, substring = true).fetchSemanticsNodes().isNotEmpty() }
        ecran.waitForIdle()
    }

    private fun photographier(nom: String) {
        ecran.waitForIdle()
        Thread.sleep(700)
        val b = instrumentation.uiAutomation.takeScreenshot()
        val d = File(app.getExternalFilesDir(null), "ecrans").apply { mkdirs() }
        File(d, "$theme-$nom.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun deposerPhoto(): Uri {
        val r = app.contentResolver
        val uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "essai-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        })!!
        r.openOutputStream(uri)!!.use { photo.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return uri
    }

    @Test fun ecransClairs() = visite(Theme.CLAIR)
    @Test fun ecransSombres() = visite(Theme.SOMBRE)

    private fun visite(t: Theme) {
        theme = t.name.lowercase()
        app.reglages.changer { it.copy(theme = t) }
        aller(Ecran.Conversations)
        attendre("Paul Essomba")
        val voix = app.base.messages(maman).last().image!!
        ecran.waitUntil(15_000) { app.vocaux.dejaLu(voix) != null }
        photographier("01-conversations")

        ecran.onNodeWithContentDescription("Rechercher").performClick()
        ecran.onNode(hasSetTextAction()).performTextInput("Kribi")
        attendre("Messages")
        photographier("15-recherche")
        ecran.onNodeWithContentDescription("Fermer la recherche").performClick()

        aller(Ecran.Conversation(estelle))
        attendre("Demander la version nette")
        photographier("02-conversation")

        aller(Ecran.Conversation(paul))
        attendre("SMS ordinaires : certaines fonctions sont limitées.")
        photographier("12-sms-ordinaires")
        ecran.onNodeWithText("En savoir plus").performClick()
        attendre("Vérifier à nouveau, 1 SMS")
        photographier("13-en-savoir-plus")
        ecran.onNodeWithText("Fermer").performClick()
        aller(Ecran.Conversation(aline))
        attendre("Renvoyer")
        photographier("14-non-envoye")

        aller(Ecran.EnvoiPhoto(estelle, deposerPhoto()))
        attendre("telle qu’Estelle", 90)
        photographier("03-envoi-photo")

        aller(Ecran.NouveauMessage)
        attendre("Aline Ngo")
        photographier("04-nouveau-message")
        aller(Ecran.Fiche(estelle))
        attendre("Photos échangées")
        photographier("05-fiche-verifiee")
        aller(Ecran.Fiche(junior))
        attendre("Contact non vérifié")
        photographier("06-fiche-non-verifiee")
        aller(Ecran.Verification(junior))
        attendre("Les codes sont identiques", 60)
        photographier("07-verification")
        val image = app.base.messages(estelle).first { it.genre == Genre.IMAGE }.id
        aller(Ecran.PleinEcran(image))
        attendre("Enregistrer la photo")
        photographier("08-photo")
        aller(Ecran.Parametres)
        attendre("Qualité proposée")
        photographier("09-parametres")

        val lignes = listOf(BilanTransport(24, 24, 4, 9, 1, 0), BilanTransport(25, 25, 5, 12, 0, 1), BilanTransport(0, 0, 0, 0, 25, 0))
        app.base.ajouter(
            Mesure(numero = estelle, sortant = true, tid = 5, parMode = 25, etat = EtatMesure.TERMINEE, prochain = 75, dureeEnvoi = 210_000, bilan = Bilan(25, lignes), date = System.currentTimeMillis()),
        )
        app.version.value++
        aller(Ecran.Performances)
        attendre("Reçus intacts")
        photographier("10-performances")
        ecran.onNodeWithText("Partager le résultat").performScrollTo()
        photographier("11-performances-resultat")
    }

    @Test fun entraideClaire() = visiterEntraide(Theme.CLAIR)
    @Test fun entraideSombre() = visiterEntraide(Theme.SOMBRE)

    private fun visiterEntraide(t: Theme) {
        theme = t.name.lowercase()
        app.reglages.changer { it.copy(theme = t) }
        aller(Ecran.Entraide)
        attendre("Activer l’entraide")
        photographier("60-entraide-presentation")
        ecran.onNodeWithText("Activer l’entraide").performClick()
        ecran.onNode(hasSetTextAction()).performTextReplacement("+237 6 99 00 00 01")
        photographier("61-entraide-numero")
        ecran.onNodeWithText("Vérifier mon numéro").performClick()
        attendre("Internet est nécessaire. Vérifiez votre connexion")
        photographier("62-entraide-sans-internet")

        val maintenant = System.currentTimeMillis()
        fun membre(n: Int, reciproque: Boolean, active: Boolean) =
            "{\"cle\":\"${android.util.Base64.encodeToString(cle(n), android.util.Base64.NO_WRAP)}\",\"reciproque\":$reciproque,\"active\":$active}"
        entraide.edit().putString("numero", "+237699000001").putString("aide", "FAMILLE").putString("limite", "50")
            .putString("famille", "[${membre(1, true, true)},${membre(2, false, false)},${membre(3, true, false)}]").commit()
        for ((jours, n) in listOf(0 to 9, 1 to 14, 3 to 22, 4 to 6)) repeat(n) { app.base.noter(sewachat.liaison.Envoi(maintenant - jours * 86_400_000L, "s", "x")) }
        val refuse = app.base.ajouter(Message(numero = maman, recu = false, genre = Genre.TEXTE, texte = "Il faut autre chose ?", etat = EtatMessage.NON_ENVOYE, date = maintenant))
        for ((e, s) in listOf(EtatMessage.RELAYE to "Oui, avec les enfants.", EtatMessage.CONFIE to "On apporte le poisson."))
            app.base.ajouter(Message(numero = maman, recu = false, genre = Genre.TEXTE, texte = s, etat = e, date = maintenant - 1000))
        app.base.ajouter(Transfert(numero = junior, sortant = false, type = TypeTrame.RELAIS, compteur = 77, k = 1, taille = 40, transport = Transport.UNICODE, etat = EtatTransfert.TERMINE, date = maintenant))
        app.base.ajouter(Message(numero = junior, recu = true, genre = Genre.TEXTE, texte = "Si tu ne payes pas demain, tu vas voir.", etat = EtatMessage.ARRIVE, compteur = 77, date = maintenant))
        app.version.value++

        aller(Ecran.Entraide)
        attendre("2 personnes")
        attendre("9 aujourd’hui")
        photographier("63-entraide-accueil")
        ecran.onNodeWithText("Aider les autres").performClick()
        attendre("Qui voulez-vous aider ?")
        photographier("64-entraide-aider")
        aller(Ecran.SmsOfferts)
        attendre("14 SMS")
        photographier("65-entraide-offerts")
        aller(Ecran.Famille)
        attendre("Peut recevoir vos messages")
        attendre("Ne vous a pas encore")
        photographier("66-entraide-famille")
        ecran.onNodeWithContentDescription("Options pour Estelle Fotso").performClick()
        ecran.onNodeWithText("Retirer de ma famille (Ma Sewa)").performClick()
        ecran.onNodeWithText("Retirer").performClick()
        attendre("Retirés par vous")
        assertTrue(!app.entraide.estProche(estelle))

        aller(Ecran.Conversation(maman))
        attendre("Demander à l’entraide, 1 SMS")
        photographier("67-entraide-conversation")
        ecran.onNodeWithText("Demander à l’entraide, 1 SMS").performClick()
        ecran.waitUntil(10_000) { app.moteur.aConfier().singleOrNull()?.idMessage == refuse }
        assertEquals("aucun SMS ne part de ce téléphone", null, app.moteur.prochainSms())

        aller(Ecran.Signaler(junior))
        attendre("Si tu ne payes pas demain")
        ecran.onNodeWithText("Menace ou insulte").performClick()
        photographier("68-entraide-signaler")
        aller(Ecran.Signaler(estelle))
        attendre("Bloquer Estelle")
        ecran.onNodeWithText("Bloquer Estelle").performClick()
        ecran.waitUntil(10_000) { app.base.contact(estelle)!!.bloque }
        aller(Ecran.Conversation(estelle))
        attendre("Contact bloqué.")
        photographier("69-bloque")
        ecran.onNodeWithText("Débloquer").performClick()
        attendreAbsence("Contact bloqué.")

        entraide.edit().putString("sanction", "{\"id\":1,\"type\":\"PROVISOIRE\",\"raison\":\"x\",\"fin\":${maintenant + 7 * 86_400_000L},\"contestee\":false,\"reponse\":null}").commit()
        app.version.value++
        aller(Ecran.Entraide)
        attendre("Entraide suspendue jusqu’au")
        photographier("70-entraide-suspendue")
        ecran.onNodeWithText("Contester").performClick()
        ecran.onNode(hasSetTextAction()).performTextInput("Mes cousins ont signalé mes messages pour plaisanter.")
        photographier("71-entraide-contester")
    }

    @Test fun enTeteQuiSeReduit() {
        for (t in listOf(Theme.CLAIR, Theme.SOMBRE)) {
            theme = t.name.lowercase()
            app.reglages.changer { it.copy(theme = t) }
            for (i in 10..29) app.moteur.recevoirOrdinaire("+2376710000$i", "Message numéro $i") { app.repertoire.nomOuNumero(it) }
            aller(Ecran.Conversations)
            attendre("Message numéro 29")
            fun haut() = ecran.onNodeWithText("Messages").fetchSemanticsNode().boundsInRoot
            val grand = haut()
            val liste = ecran.onNode(hasScrollToIndexAction())
            liste.performTouchInput { swipe(center, center.copy(y = center.y - 300f), 600) }
            photographier("44-en-tete-a-moitie")
            repeat(3) { liste.performTouchInput { swipe(center, center.copy(y = center.y - 700f), 400) } }
            photographier("45-en-tete-reduit")
            val petit = haut()
            assertTrue("${grand.height} puis ${petit.height}", petit.height < grand.height / 3)
            assertTrue("le titre reste en haut", petit.top >= 0 && petit.bottom < grand.bottom)
            ecran.onNodeWithContentDescription("Rechercher").performClick()
            attendreBouton("Fermer la recherche")
            ecran.onNodeWithContentDescription("Fermer la recherche").performClick()
            attendreBouton("Paramètres")
            ecran.waitUntil(10_000) { haut().height == grand.height }
            vider()
        }
    }

    private fun attendreAbsence(texte: String) = ecran.waitUntil(15_000) { ecran.onAllNodesWithText(texte, substring = true).fetchSemanticsNodes().isEmpty() }

    @Test fun expediteursQuiNeSontPasDesTelephones() {
        aller(Ecran.Conversation("MTN"))
        attendre("Vous ne pouvez pas répondre à cet expéditeur.")
        photographier("40-operateur")
        assertEquals(0, ecran.onAllNodesWithText("SMS ordinaires", substring = true).fetchSemanticsNodes().size)
        aller(Ecran.Conversation("8787"))
        attendre("Répondez OUI")
        assertEquals("ni photo ni voix vers un numéro court", 0, ecran.onAllNodesWithContentDescription("Joindre une photo").fetchSemanticsNodes().size)
        ecran.onNode(hasSetTextAction()).performTextInput("OUI")
        attendre("1 SMS")
        photographier("41-numero-court")
        aller(Ecran.NouveauMessage)
        attendre("Aline Ngo")
        assertEquals(0, ecran.onAllNodesWithText("MTN").fetchSemanticsNodes().size)
    }

    @Test fun smsRecuDUnInconnu() {
        aller(Ecran.Conversations)
        attendre("Junior Mbarga")
        app.moteur.recevoirOrdinaire("+237671000009", "Bonjour, c’est le plombier") { app.repertoire.nomOuNumero(it) }
        attendre("c’est le plombier")
        attendre("+237 6 71 00 00 09")
    }

    @Test fun messageIllisible() {
        app.base.ajouter(Message(numero = paul, recu = true, genre = Genre.TEXTE, etat = EtatMessage.ILLISIBLE, date = System.currentTimeMillis(), lu = true, clair = true))
        app.version.value++
        aller(Ecran.Conversations)
        attendre("Message illisible")
        aller(Ecran.Conversation(paul))
        attendre("Message illisible sur ce téléphone.")
        photographier("42-illisible")
    }

    @Test fun reporterLaProposition() {
        aller(Ecran.Conversations)
        attendre("Faites de SewaSMS l’application SMS")
        ecran.onNodeWithText("Plus tard").performClick()
        attendreAbsence("Faites de SewaSMS l’application SMS")
        aller(Ecran.Parametres)
        attendre("Choisir SewaSMS pour tous vos SMS")
    }

    @Test fun ecrireDepuisUneAutreApplication() {
        val i = android.content.Intent(android.content.Intent.ACTION_SENDTO, Uri.parse("smsto:671000008?body=J%27arrive%20%26%20je%20t%27appelle")).setPackage(app.packageName)
        assertEquals("J'arrive & je t'appelle", LienSms.lire(i)!!.texte)
        val origine = ecran.activity.intent
        ecran.runOnUiThread { ecran.activity.startActivity(i) }
        attendre("J'arrive & je t'appelle")
        photographier("43-depuis-une-autre-application")
        // L'outil d'essai reconnaît l'écran à son intention de départ.
        ecran.runOnUiThread { ecran.activity.intent = origine }
        val c = app.base.contacts().single { it.numero.endsWith("671000008") }
        assertEquals("rien ne part seul", 0, app.base.messages(c.numero).size)
        assertEquals(null, LienSms.lire(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://exemple.cm"))))
    }

    @Test fun ecrireUnTexte() {
        aller(Ecran.Conversation(junior))
        attendre("Prends le chargeur")
        ecran.onNode(hasSetTextAction()).performTextInput("J’arrive dans dix minutes")
        attendre("1 SMS")
        photographier("20-saisie")
        ecran.onNodeWithContentDescription("Envoyer").performClick()
        ecran.waitUntil(10_000) { app.base.messages(junior).last().texte == "J’arrive dans dix minutes" }
        ecran.waitUntil(30_000) { app.base.messages(junior).last().etat == EtatMessage.EN_COURS }
        assertTrue("les messages affichés sont lus", app.base.messages(junior).all { it.lu })
    }

    @Test fun envoyerPuisAnnulerUnePhoto() {
        val photo = deposerPhoto()
        aller(Ecran.Conversation(junior))
        ecran.runOnUiThread { app.navigation.aller(Ecran.EnvoiPhoto(junior, photo)) }
        attendre("telle que Junior", 90)
        ecran.onNodeWithText("Normale").performScrollTo().performClick()
        attendre("telle que Junior", 90)
        val nb = app.moteur.nbSmsImage(app.base.contact(junior)!!, Mode.NORMALE)
        ecran.onNodeWithText("Envoyer $nb SMS").performClick()
        attendre("5 SMS sur $nb", 60)
        photographier("21-envoi-en-cours")
        ecran.onNodeWithText("Annuler").performClick()
        attendre("Annulé")
        val m = app.base.messages(junior).last()
        assertEquals(Mode.NORMALE, m.mode)
        assertNotNull(app.photos.lire(m.image!!))
    }

    @Test fun ecrireAUnNouveauNumero() {
        val nouveau = "+237671000006"
        aller(Ecran.NouveauMessage)
        ecran.onNode(hasSetTextAction()).performTextInput("+237 6 71 00 00 06")
        attendre("Écrire à ce numéro")
        ecran.onNodeWithText("Écrire à ce numéro").performClick()
        attendre("SMS ordinaires")
        assertEquals("rien ne part avant le premier message", 0, app.base.contact(nouveau)!!.nbCles)
        ecran.onNode(hasSetTextAction()).performTextInput("Bonjour")
        attendre("2 SMS")
        photographier("24-premier-message")
        ecran.onNodeWithContentDescription("Envoyer").performClick()
        // Le texte part sans attendre l'autre téléphone.
        ecran.waitUntil(20_000) { app.base.messages(nouveau).singleOrNull()?.etat == EtatMessage.ENVOYE }
        attendre("Envoyé")
        assertEquals(EtatContact.ATTENTE, app.base.contact(nouveau)!!.etat)
    }

    private fun attendreBouton(nom: String) = ecran.waitUntil(15_000) { ecran.onAllNodesWithContentDescription(nom).fetchSemanticsNodes().isNotEmpty() }

    @Test fun enregistrerEcouterPuisEnvoyerUneVoix() {
        Enregistreur.simulation = voixDEssai(6)
        aller(Ecran.Conversation(junior))
        attendre("Prends le chargeur")
        // Le micro laisse la place à l'envoi dès que l'on écrit.
        ecran.onNode(hasSetTextAction()).performTextInput("Oui")
        attendreBouton("Envoyer")
        ecran.onNode(hasSetTextAction()).performTextReplacement("")
        attendreBouton("Enregistrer un message vocal")
        ecran.onNodeWithContentDescription("Enregistrer un message vocal").performTouchInput { click() }
        attendre("0:03")
        photographier("32-enregistrement")
        ecran.onNodeWithContentDescription("Arrêter et écouter").performClick()
        attendreBouton("Écouter")
        photographier("33-vocal-pret")
        assertEquals("rien ne part avant l'envoi", 2, app.base.messages(junior).size)
        ecran.onNodeWithContentDescription("Envoyer le message vocal").performClick()
        ecran.waitUntil(20_000) { app.base.messages(junior).last().genre == Genre.VOIX }
        val m = app.base.messages(junior).last()
        assertTrue("durée ${m.duree}", m.duree in 2000..7000)
        attendre("SMS sur")
        photographier("34-vocal-en-cours")
        app.moteur.annuler(m.id)
    }

    @Test fun garderLeMicroEnfonce() {
        Enregistreur.simulation = voixDEssai(6)
        aller(Ecran.Conversation(junior))
        attendreBouton("Enregistrer un message vocal")
        val bouton = ecran.onNodeWithContentDescription("Enregistrer un message vocal")
        // Glisser à gauche annule.
        bouton.performTouchInput { down(center) }
        attendre("0:01")
        photographier("35-micro-tenu")
        ecran.onNodeWithContentDescription("Envoyer le message vocal").performTouchInput {
            moveBy(androidx.compose.ui.geometry.Offset(-width * 4f, 0f))
            up()
        }
        attendreBouton("Enregistrer un message vocal")
        assertEquals(2, app.base.messages(junior).size)
        // Lever le doigt envoie.
        bouton.performTouchInput { down(center) }
        attendre("0:02")
        ecran.onNodeWithContentDescription("Envoyer le message vocal").performTouchInput { up() }
        ecran.waitUntil(20_000) { app.base.messages(junior).last().genre == Genre.VOIX }
        app.moteur.annuler(app.base.messages(junior).last().id)
    }

    @Test fun ecouterUneVoix() {
        aller(Ecran.Conversation(maman))
        attendreBouton("Écouter")
        ecran.onNodeWithContentDescription("Écouter").performClick()
        attendreBouton("Mettre en pause")
        ecran.waitUntil(20_000) { (app.lecteur.etat.value?.position ?: 0f) > 0.05f }
        photographier("36-ecoute")
        ecran.onNodeWithContentDescription("Mettre en pause").performClick()
        val arret = app.lecteur.etat.value!!
        assertTrue(!arret.enLecture && arret.position > 0.05f)
    }

    @Test fun voixVersUnTelephoneSansReponse() {
        Enregistreur.simulation = voixDEssai(6)
        aller(Ecran.Conversation(paul))
        attendreBouton("Enregistrer un message vocal")
        ecran.onNodeWithContentDescription("Enregistrer un message vocal").performTouchInput { click() }
        attendre("0:02")
        ecran.onNodeWithContentDescription("Envoyer le message vocal").performClick()
        attendre("Envoyer quand même")
        photographier("37-avertissement-voix")
        ecran.onNode(hasText("Envoyer quand même", substring = true)).performClick()
        ecran.waitUntil(20_000) { app.base.messages(paul).last().let { it.genre == Genre.VOIX && it.clair } }
        app.moteur.annuler(app.base.messages(paul).last().id)
    }

    @Test fun silenceSignale() {
        Enregistreur.simulation = ShortArray(16_000)
        aller(Ecran.Conversation(junior))
        attendreBouton("Enregistrer un message vocal")
        ecran.onNodeWithContentDescription("Enregistrer un message vocal").performTouchInput { click() }
        attendre("0:01")
        ecran.onNodeWithContentDescription("Envoyer le message vocal").performClick()
        attendre("Aucune voix entendue")
        photographier("38-silence")
        assertEquals(2, app.base.messages(junior).size)
    }

    private fun options(texte: String) {
        ecran.onNodeWithText(texte).performTouchInput { longClick() }
        attendre("Supprimer")
    }

    @Test fun photoVersUnTelephoneSansReponse() {
        val photo = deposerPhoto()
        aller(Ecran.Conversation(paul))
        ecran.runOnUiThread { app.navigation.aller(Ecran.EnvoiPhoto(paul, photo)) }
        attendre("telle que Paul", 90)
        val nb = app.moteur.nbSmsImage(app.base.contact(paul)!!, app.reglages.choix.value.qualite)
        ecran.onNodeWithText("Envoyer $nb SMS").performClick()
        attendre("Envoyer quand même")
        photographier("26-avertissement-photo")
        ecran.onNodeWithText("Envoyer quand même, $nb SMS").performClick()
        ecran.waitUntil(60_000) { app.base.transfertsActifs().any { it.type == TypeTrame.IMG_CLAIR && it.prochain > 1 } }
        assertTrue(app.base.messages(paul).last().clair)
        app.moteur.annuler(app.base.messages(paul).last().id)
    }

    @Test fun modifierPuisSupprimer() {
        aller(Ecran.Conversation(estelle))
        attendre("Superbe")
        options("Superbe. Garde-la bien.")
        photographier("27-options")
        ecran.onNodeWithText("Modifier").performClick()
        attendre("Le nouveau texte remplacera l’ancien.")
        ecran.onNode(hasSetTextAction()).performTextReplacement("Superbe photo.")
        attendre("1 SMS")
        photographier("28-modification")
        ecran.onNodeWithContentDescription("Envoyer la modification").performClick()
        ecran.waitUntil(20_000) { app.base.messages(estelle).last().changement == Changement.MODIFIE }
        attendre("Modifié")
        options("Superbe photo.")
        ecran.onNodeWithText("Supprimer").performClick()
        attendre("Supprimer pour tous, 1 SMS")
        photographier("29-supprimer-message")
        ecran.onNodeWithText("Supprimer pour tous, 1 SMS").performClick()
        ecran.waitUntil(20_000) { app.base.messages(estelle).last().changement == Changement.SUPPRIME }
        attendre("Message supprimé")
        photographier("30-message-supprime")
        options("Message supprimé")
        ecran.onNodeWithText("Supprimer").performClick()
        attendre("Il sera effacé de ce téléphone.")
        ecran.onNodeWithText("Supprimer").performClick()
        ecran.waitUntil(10_000) { app.base.messages(estelle).none { it.changement.supprime } }
    }

    @Test fun corrigerUnSmsOrdinaire() {
        aller(Ecran.Conversation(paul))
        attendre("nouveau numéro")
        options("Bonjour Paul, c’est mon nouveau numéro")
        ecran.onNodeWithText("Modifier").performClick()
        attendre("Paul recevra un nouveau SMS")
        photographier("31-correction")
        ecran.onNodeWithContentDescription("Abandonner la modification").performClick()
        options("Bonjour Paul, c’est mon nouveau numéro")
        ecran.onNodeWithText("Supprimer").performClick()
        attendre("Paul le gardera")
        ecran.onNodeWithText("Supprimer").performClick()
        ecran.waitUntil(10_000) { app.base.messages(paul).isEmpty() }
    }

    @Test fun supprimerUneConversationDepuisLaListe() {
        aller(Ecran.Conversations)
        attendre("Junior Mbarga")
        ecran.onNodeWithText("Junior Mbarga").performTouchInput { longClick() }
        attendre("Tous les messages échangés avec Junior")
        ecran.onNodeWithText("Supprimer").performClick()
        ecran.waitUntil(10_000) { app.base.messages(junior).isEmpty() }
    }

    @Test fun contactVerifieQuiChangeDeTelephone() {
        val autre = Cles(ByteArray(32) { 9 }).publique
        app.base.enregistrer(app.base.contact(estelle)!!.copy(cleEnAttente = autre))
        app.version.value++
        aller(Ecran.Conversation(estelle))
        attendre("Continuer, 1 SMS")
        photographier("25-telephone-change")
        ecran.onNodeWithText("Continuer, 1 SMS").performClick()
        ecran.waitUntil(15_000) { app.base.contact(estelle)!!.let { it.etat == EtatContact.NON_VERIFIE && it.clePublique.contentEquals(autre) } }
    }

    @Test fun supprimerUneConversation() {
        aller(Ecran.Conversation(estelle))
        attendre("Superbe")
        ecran.onNode(hasContentDescription("Plus d’options")).performClick()
        ecran.onNode(hasText("Supprimer la conversation")).performClick()
        photographier("22-suppression")
        ecran.onNode(hasText("Supprimer")).performClick()
        ecran.waitUntil(10_000) { app.base.messages(estelle).isEmpty() }
        assertNotNull(app.base.contact(estelle))
    }

    @Test fun numerosCamerounais() {
        val r = app.repertoire
        assertEquals("+237699000001", r.international("+237 6 99 00 00 01"))
        assertEquals("+237620000001", r.international("237620000001"))
        assertEquals(null, r.international("MTN"))
        assertEquals(null, r.international("8787"))
        assertEquals("MTN", r.adresse("MTN"))
        assertEquals("8787", r.adresse(" 8787 "))
        assertEquals("MTN", Repertoire.afficher("MTN"))
        assertEquals("+237 6 99 00 00 01", Repertoire.afficher("+237699000001"))
    }

    @Test fun mesurerLeTelephone() {
        aller(Ecran.Performances)
        ecran.onNodeWithText("Mesurer ce téléphone").performClick()
        attendre("Mesurer à nouveau", 180)
        photographier("23-performances-mesurees")
        assertNotNull(Vitesse.lire(app.reglages.performances))
    }
}
