package sewachat.scenarios

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sewachat.protocole.*
import kotlin.random.Random

/** Les mêmes scénarios valident la base en mémoire (ordinateur) et la vraie base (Android). */
abstract class Scenarios {
    abstract fun stockage(nom: String): Stockage

    private fun banc(perte: Double = 0.0, graine: Int = 1) = Banc(::stockage, perte, graine)
    private val Banc.contactB get() = a.s.contact(b.numero)!!
    private fun Banc.recusParB() = b.s.messages(a.numero).filter { it.recu }

    @Test fun premierMessageSansRienAttendre() {
        val n = banc()
        n.a.moteur.ouvrir(n.b.numero, "B")
        n.attendre(20)
        assertEquals("ouvrir une conversation ne coûte rien", 0, n.a.envoyes)
        assertEquals(2, n.a.moteur.nbSmsTexte(n.contactB, "Bonjour"))
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Bonjour, le bus part à 17 h")!!
        n.attendre(40)
        assertEquals("un SMS ordinaire, plus la clé", 2, n.a.envoyes)
        assertEquals(EtatMessage.ENVOYE, n.a.s.message(id)!!.etat)
        val recu = n.recusParB().single()
        assertEquals("Bonjour, le bus part à 17 h", recu.texte)
        assertTrue(recu.clair)
        // Les téléphones se sont reliés seuls : la suite est chiffrée et confirmée.
        assertTrue(n.contactB.peutEcrire)
        assertEquals(1, n.a.moteur.nbSmsTexte(n.contactB, "Bonjour"))
        val suite = n.a.moteur.envoyerTexte(n.b.numero, "Prends un parapluie")!!
        n.b.moteur.envoyerTexte(n.a.numero, "Merci")
        n.attendre(30)
        assertEquals(EtatMessage.RECU, n.a.s.message(suite)!!.etat)
        assertTrue(!n.recusParB().last().clair && n.recusParB().last().texte == "Prends un parapluie")
        assertEquals("Merci", n.a.s.messages(n.b.numero).last { it.recu }.texte)
    }

    @Test fun sansSewaSmSLesTextesPartent() {
        val n = banc()
        n.b.sewachat = false
        n.a.moteur.ouvrir(n.b.numero, "B")
        val ids = listOf("Salut", "Tu viens ?").map { n.a.moteur.envoyerTexte(n.b.numero, it)!! }
        n.attendre(600)
        assertEquals(setOf("Salut", "Tu viens ?"), n.b.smsLisibles.toSet())
        assertEquals("la clé ne part qu'une fois", 3, n.a.envoyes)
        assertTrue(ids.all { n.a.s.message(it)!!.etat == EtatMessage.ENVOYE })
        // Sa réponse, écrite depuis son application SMS, arrive dans la conversation.
        n.a.moteur.recevoirOrdinaire(n.b.numero, "J'arrive")
        assertEquals("J'arrive", n.a.s.messages(n.b.numero).last { it.recu }.texte)
        // Une correction part comme un nouveau SMS.
        val m = n.a.s.message(ids[1])!!
        assertTrue(n.a.moteur.parCorrection(n.contactB, m))
        assertTrue(!n.a.moteur.peutSupprimerPourTous(n.contactB, m))
        n.a.moteur.corriger(ids[1], "Tu viens demain ?")
        n.attendre(20)
        assertEquals("Correction : Tu viens demain ?", n.b.smsLisibles.last())
        assertEquals(Changement.MODIFIE, n.a.s.message(ids[1])!!.changement)
        assertEquals("Tu viens demain ?", n.a.s.message(ids[1])!!.texte)
    }

    @Test fun tousLesSmsApparaissent() {
        val n = banc()
        for (de in listOf("+237650000009", "MTN", "8787")) n.a.moteur.recevoirOrdinaire(de, "Bonjour de $de") { "Nom de $it" }
        for (de in listOf("+237650000009", "MTN", "8787")) assertEquals("Bonjour de $de", n.a.s.messages(de).single().texte)
        assertEquals("Nom de MTN", n.a.s.contact("MTN")!!.nom)
        n.attendre(20)
        assertEquals("recevoir ne coûte rien", 0, n.a.envoyes)
        // On ne répond pas à un nom, et un numéro court ne reçoit que du texte.
        assertNull(n.a.moteur.envoyerTexte("MTN", "Bonjour"))
        val court = n.a.s.contact("8787")!!
        assertEquals("aucune clé pour un numéro court", 1, n.a.moteur.nbSmsTexte(court, "SOLDE"))
        assertNull(n.a.moteur.envoyerImage("8787", ByteArray(900) { 5 }, Mode.APERCU, null))
    }

    @Test fun reprendreLesSmsDuTelephone() {
        val n = banc()
        n.a.moteur.ouvrir(n.b.numero, "B")
        n.a.moteur.recevoirOrdinaire(n.b.numero, "Tu viens ?")
        n.a.moteur.envoyerTexte(n.b.numero, "Oui")
        n.attendre(10)
        fun sms(numero: String, recu: Boolean, texte: String, age: Long) =
            Message(numero = numero, recu = recu, genre = Genre.TEXTE, texte = texte, etat = if (recu) EtatMessage.ARRIVE else EtatMessage.ENVOYE, date = n.heure - age, clair = true)
        val jour = Moteur.JOUR
        val anciens = listOf(
            sms(n.b.numero, true, "Tu viens ?", 9_000), sms(n.b.numero, false, "Oui", 8_000), sms(n.b.numero, true, "Tu viens ?", 3 * jour),
            sms(n.b.numero, false, "Correction : Oui.", 5_000), sms("MTN", true, "Votre solde", 2 * jour),
        )
        repeat(2) { n.a.moteur.importer(anciens) { "Nom de $it" } }
        assertEquals("rien en double, le plus ancien en premier", listOf("Tu viens ?", "Tu viens ?", "Oui"), n.a.s.messages(n.b.numero).map { it.texte })
        assertEquals("Votre solde", n.a.s.messages("MTN").single().texte)
        assertEquals("Nom de MTN", n.a.s.contact("MTN")!!.nom)
        assertEquals("B", n.contactB.nom)
    }

    /** La panne vue avec un destinataire sans crédit : le mode standard ne passe pas et son téléphone ne peut pas le dire. */
    @Test fun mediasSansCreditNiModeStandard() {
        for (graine in 1..10) {
            val n = banc(graine = graine)
            n.bloques = setOf(Transport.BINAIRE)
            n.b.issue = Issue.REFUSE
            n.a.moteur.ouvrir(n.b.numero, "B")
            val photo = Random(3).nextBytes(n.a.moteur.budget(n.contactB, Mode.APERCU))
            val son = voix(10, 1500)
            n.a.moteur.envoyerImage(n.b.numero, photo, Mode.APERCU, null)
            n.a.moteur.envoyerVoix(n.b.numero, son)
            // Un SMS de chaque média se perd.
            var perdus = 0
            val vus = HashMap<Int, Int>()
            n.saboter = { o ->
                val t = Trame.lire(o)
                if (t != null && t.type.clair && vus.merge(t.tid, 1, Int::plus) == 1 + graine % 5) ByteArray(1).also { perdus++ } else o
            }
            n.attendre(300)
            assertEquals(2, perdus)
            assertArrayEquals(photo, n.b.s.lireImage(n.recusParB().single { it.genre == Genre.IMAGE }.image!!))
            assertArrayEquals(son, n.b.s.lireImage(n.recusParB().single { it.genre == Genre.VOIX }.image!!))
            assertEquals("rien n'est parti de chez lui", 0, n.b.envoyes)
        }
    }

    @Test fun applicationReinstalleeSansCredit() {
        val n = banc()
        n.lier()
        n.b.reinstaller(stockage("b2"))
        n.b.issue = Issue.REFUSE
        n.a.moteur.envoyerImage(n.b.numero, ByteArray(900) { 5 }, Mode.APERCU, null)
        n.attendre(300)
        assertEquals("le destinataire est prévenu, une seule fois", EtatMessage.ILLISIBLE, n.recusParB().single().etat)
        // Il recharge : les téléphones se relient et la suite est chiffrée.
        n.b.issue = Issue.ENVOYE
        n.b.moteur.envoyerTexte(n.a.numero, "Reçu")
        n.attendre(60)
        assertTrue(n.contactB.peutEcrire)
        n.a.moteur.envoyerTexte(n.b.numero, "Parfait")
        n.attendre(30)
        assertTrue(n.recusParB().last().let { it.texte == "Parfait" && !it.clair })
    }

    @Test fun destinataireSansCredit() {
        val n = banc()
        n.b.issue = Issue.REFUSE
        n.a.moteur.ouvrir(n.b.numero, "B")
        val texte = n.a.moteur.envoyerTexte(n.b.numero, "Bonjour")!!
        val octets = Random(3).nextBytes(n.a.moteur.budget(n.contactB, Mode.APERCU))
        val photo = n.a.moteur.envoyerImage(n.b.numero, octets, Mode.APERCU, null)!!
        val prevu = 1 + 1 + n.a.moteur.nbSmsImage(n.contactB, Mode.APERCU)
        n.attendre(300)
        assertEquals("rien de plus que prévu", prevu, n.a.envoyes)
        assertEquals(EtatMessage.ENVOYE, n.a.s.message(texte)!!.etat)
        assertEquals(EtatMessage.NON_CONFIRME, n.a.s.message(photo)!!.etat)
        val recus = n.recusParB()
        assertEquals("Bonjour", recus.single { it.genre == Genre.TEXTE }.texte)
        assertArrayEquals(octets, n.b.s.lireImage(recus.single { it.genre == Genre.IMAGE }.image!!))
        assertEquals("rien n'est parti de chez lui", 0, n.b.envoyes)
        // Il recharge et répond : sa clé part avec son message, et les téléphones sont reliés.
        n.b.issue = Issue.ENVOYE
        assertEquals(2, n.b.moteur.nbSmsTexte(n.b.s.contact(n.a.numero)!!, "Merci"))
        n.b.moteur.envoyerTexte(n.a.numero, "Merci")
        n.attendre(120)
        assertEquals("Merci", n.a.s.messages(n.b.numero).single { it.recu }.texte)
        assertTrue(n.contactB.peutEcrire)
    }

    @Test fun creditEpuiseApresLaLiaison() {
        val n = banc()
        n.lier()
        n.b.issue = Issue.REFUSE
        n.a.moteur.envoyerTexte(n.b.numero, "Allô")
        n.a.moteur.envoyerImage(n.b.numero, ByteArray(900) { 5 }, Mode.APERCU, null)
        n.attendre(300)
        assertEquals(2, n.recusParB().size)
        assertTrue(n.a.s.messages(n.b.numero).all { it.etat == EtatMessage.NON_CONFIRME })
    }

    @Test fun photoSansCle() {
        val n = banc()
        // La clé se perd, la photo arrive quand même.
        n.saboter = { o -> if (Trame.lire(o)?.type == TypeTrame.KEY) ByteArray(1) else o }
        n.a.moteur.ouvrir(n.b.numero, "B")
        n.a.moteur.envoyerImage(n.b.numero, ByteArray(900) { 5 }, Mode.APERCU, Mode.NORMALE)
        n.attendre(15)
        n.saboter = null
        n.attendre(60)
        val m = n.recusParB().single()
        assertTrue(m.clair)
        assertEquals(Mode.NORMALE, m.modeMax)
        assertTrue("la photo a suffi à relier les téléphones", n.contactB.peutEcrire && n.b.s.contact(n.a.numero)!!.peutEcrire)
        n.b.moteur.demanderNette(m.id)
        n.attendre(20)
        assertTrue("la version nette peut être demandée", n.a.moteur.nettePreparable() != null)
    }

    @Test fun lesDeuxEcriventEnMemeTemps() {
        val n = banc()
        n.a.moteur.ouvrir(n.b.numero, "B")
        n.b.moteur.ouvrir(n.a.numero, "A")
        n.a.moteur.envoyerTexte(n.b.numero, "Tu es là ?")
        n.b.moteur.envoyerTexte(n.a.numero, "Je t'écris")
        n.attendre(60)
        assertEquals("Tu es là ?", n.recusParB().single().texte)
        assertEquals("Je t'écris", n.a.s.messages(n.b.numero).single { it.recu }.texte)
        assertTrue(n.a.envoyes <= 4 && n.b.envoyes <= 4)
        assertTrue(n.contactB.peutEcrire)
    }

    @Test fun modifierUnTexte() {
        val n = banc()
        n.lier()
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Rendez-vous à 15 h")!!
        n.attendre(20)
        assertTrue(!n.a.moteur.parCorrection(n.contactB, n.a.s.message(id)!!))
        n.a.moteur.corriger(id, "Rendez-vous à 16 h")
        n.attendre(20)
        val m = n.recusParB().single()
        assertEquals("Rendez-vous à 16 h", m.texte)
        assertEquals(Changement.MODIFIE, m.changement)
        assertEquals(Changement.MODIFIE, n.a.s.message(id)!!.changement)
        assertEquals("l'état du message ne change pas", EtatMessage.RECU, n.a.s.message(id)!!.etat)
        // Effacé chez le destinataire, il ne réapparaît pas.
        n.b.moteur.supprimerMessage(m.id)
        n.a.moteur.corriger(id, "Rendez-vous à 17 h")
        n.attendre(20)
        assertTrue(n.recusParB().isEmpty())
    }

    @Test fun modifierAvantLEnvoi() {
        val n = banc()
        n.lier()
        n.a.issue = Issue.PAS_DE_RESEAU
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Fautte")!!
        n.attendre(20)
        n.a.moteur.corriger(id, "Faute")
        n.a.issue = Issue.ENVOYE
        n.attendre(20)
        assertEquals("Faute", n.recusParB().single().texte)
        assertEquals(Changement.AUCUN, n.a.s.message(id)!!.changement)
    }

    @Test fun modificationAvantLeMessage() {
        val n = banc()
        n.lier()
        n.perte = 1.0
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Premier")!!
        n.attendre(5)
        n.perte = 0.0
        n.a.moteur.corriger(id, "Second")
        n.attendre(200)
        assertEquals("le premier texte arrive en retard et reste masqué", "Second", n.recusParB().single().texte)
    }

    @Test fun supprimerPourTous() {
        val n = banc()
        n.lier()
        val texte = n.a.moteur.envoyerTexte(n.b.numero, "Secret")!!
        val photo = n.a.moteur.envoyerImage(n.b.numero, ByteArray(900) { 5 }, Mode.APERCU, Mode.NORMALE)!!
        n.attendre(60)
        val image = n.recusParB().single { it.genre == Genre.IMAGE }.image!!
        val avant = n.a.envoyes
        for (id in listOf(texte, photo)) n.a.moteur.supprimerPourTous(id)
        n.attendre(30)
        assertEquals("1 SMS par message", avant + 2, n.a.envoyes)
        for (m in n.recusParB() + n.a.s.messages(n.b.numero)) {
            assertEquals(Changement.SUPPRIME, m.changement)
            assertEquals("", m.texte)
            assertNull(m.image)
        }
        assertNull(n.b.s.lireImage(image))
        // La trace s'efface ensuite de chaque côté.
        n.a.moteur.supprimerMessage(texte)
        assertNull(n.a.s.message(texte))
    }

    @Test fun suppressionRefuseeParLeReseau() {
        val n = banc()
        n.lier()
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Secret")!!
        n.attendre(20)
        n.a.issue = Issue.REFUSE
        n.a.moteur.supprimerPourTous(id)
        n.attendre(30)
        assertEquals(Changement.SUPPR_ECHEC, n.a.s.message(id)!!.changement)
        n.a.issue = Issue.ENVOYE
        n.a.moteur.supprimerPourTous(id)
        n.attendre(30)
        assertEquals(Changement.SUPPRIME, n.recusParB().single().changement)
    }

    @Test fun supprimerPendantLEnvoi() {
        val n = banc()
        n.lier()
        val id = n.a.moteur.envoyerImage(n.b.numero, ByteArray(4000) { 7 }, Mode.NORMALE, null)!!
        n.attendre(30)
        n.a.moteur.supprimerMessage(id)
        val avant = n.a.envoyes
        n.attendre(120)
        assertEquals("un seul SMS pour prévenir", avant + 1, n.a.envoyes)
        assertTrue(n.recusParB().isEmpty() && n.a.s.messages(n.b.numero).isEmpty())
    }

    @Test fun faussePhotoNeModifieRien() {
        val n = banc()
        n.lier()
        n.a.moteur.envoyerTexte(n.b.numero, "Vrai")
        n.attendre(20)
        val compteur = n.recusParB().single().compteur
        // Un tiers imite une suppression, sans chiffrement.
        val clair = ByteArray(Transport.BINAIRE.capacite - TAILLE_CODE)
        clair[0] = 6
        clair[2] = 2
        clair[4] = compteur.toByte()
        val bloc = Lien.ouvert.sceller(TypeTrame.IMG_CLAIR, 40, 1, clair)
        n.b.moteur.recevoir(n.a.numero, Transport.BINAIRE, Trame(TypeTrame.IMG_CLAIR, 40, 0, 1, bloc).octets())
        assertEquals("Vrai", n.recusParB().single().texte)
    }

    @Test fun texteLongDansLesTroisTransports() {
        for (t in Transport.entries) {
            val n = banc()
            n.lier()
            n.a.moteur.choisirTransport(n.b.numero, t)
            val texte = "Un message assez long, avec des accents : été, forêt, où. ".repeat(9)
            val prevu = n.a.moteur.nbSmsTexte(n.contactB, texte)
            val avant = n.a.envoyes
            n.a.moteur.envoyerTexte(n.b.numero, texte)
            n.attendre(60)
            assertEquals(texte, n.recusParB().single().texte)
            assertTrue(n.a.envoyes - avant <= prevu)
        }
    }

    @Test fun apercuPuisVersionNetteMalgreLesPertes() {
        for (graine in 1..6) {
            val n = banc(graine = graine)
            n.lier()
            n.perte = 0.08
            val apercu = Random(graine).nextBytes(n.a.moteur.budget(n.contactB, Mode.APERCU))
            assertEquals(1005, apercu.size)
            val id = n.a.moteur.envoyerImage(n.b.numero, apercu, Mode.APERCU, Mode.NORMALE)!!
            n.attendre(400)
            var m = n.recusParB().single()
            assertArrayEquals(apercu, n.b.s.lireImage(m.image!!))
            assertEquals(Mode.NORMALE, m.modeMax)
            assertEquals(EtatMessage.RECU, n.a.s.message(id)!!.etat)

            var demandes = 0
            val nette = Random(-graine).nextBytes(n.a.moteur.budget(n.contactB, Mode.NORMALE, true))
            while (n.a.moteur.nettePreparable() == null && demandes++ < 5) {
                n.b.moteur.demanderNette(m.id)
                n.attendre(20)
            }
            n.a.moteur.fournirNette(n.a.moteur.nettePreparable()!!.id, nette)
            n.attendre(600)
            m = n.recusParB().single()
            assertEquals(EtatNette.OBTENUE, m.nette)
            assertEquals(Mode.NORMALE, m.mode)
            assertArrayEquals(nette, n.b.s.lireImage(m.image!!))
        }
    }

    @Test fun netteRefuseeSiNonAutorisee() {
        val n = banc()
        n.lier()
        n.a.moteur.envoyerImage(n.b.numero, ByteArray(900) { 5 }, Mode.APERCU, null)
        n.attendre(60)
        val m = n.recusParB().single()
        assertNull(m.modeMax)
        // Un téléphone modifié pourrait quand même demander.
        n.b.s.modifier(m.copy(modeMax = Mode.DETAILLEE))
        n.b.moteur.demanderNette(m.id)
        n.attendre(20)
        assertNull(n.a.moteur.nettePreparable())
        assertEquals(EtatNette.INDISPONIBLE, n.b.s.message(m.id)!!.nette)
    }

    @Test fun nonConfirmePuisRenvoi() {
        val n = banc()
        n.lier()
        n.perte = 1.0
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Allô")!!
        n.attendre(300)
        assertEquals(EtatMessage.NON_CONFIRME, n.a.s.message(id)!!.etat)
        n.perte = 0.0
        n.a.moteur.renvoyer(id)
        n.attendre(60)
        assertEquals(EtatMessage.RECU, n.a.s.message(id)!!.etat)
        assertEquals("Allô", n.recusParB().single().texte)
    }

    @Test fun creditEpuise() {
        val n = banc()
        n.lier()
        n.a.issue = Issue.REFUSE
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Allô")!!
        n.attendre(30)
        assertEquals(EtatMessage.NON_ENVOYE, n.a.s.message(id)!!.etat)
        n.a.issue = Issue.ENVOYE
        n.a.moteur.renvoyer(id)
        n.attendre(30)
        assertEquals(EtatMessage.RECU, n.a.s.message(id)!!.etat)
    }

    @Test fun sansReseauRienNeSePerd() {
        val n = banc()
        n.lier()
        n.a.issue = Issue.PAS_DE_RESEAU
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Allô")!!
        n.attendre(600)
        assertEquals(EtatMessage.ATTENTE, n.a.s.message(id)!!.etat)
        n.a.issue = Issue.ENVOYE
        n.attendre(30)
        assertEquals(EtatMessage.RECU, n.a.s.message(id)!!.etat)
    }

    @Test fun annulation() {
        val n = banc()
        n.lier()
        val id = n.a.moteur.envoyerImage(n.b.numero, ByteArray(4000) { 7 }, Mode.NORMALE, null)!!
        n.attendre(30)
        n.a.moteur.annuler(id)
        val avant = n.a.envoyes
        n.attendre(120)
        assertEquals(EtatMessage.ANNULE, n.a.s.message(id)!!.etat)
        assertEquals("un seul SMS pour prévenir", avant + 1, n.a.envoyes)
        assertTrue(n.recusParB().isEmpty())
        assertTrue(n.b.s.transfertsActifs().isEmpty())
    }

    private fun cle(k: ByteArray) = Trame(TypeTrame.KEY, 0, 0, 0, k + byteArrayOf(0, 0, 0, 0)).octets()

    @Test fun nouvelleCleDUnContactVerifie() {
        val n = banc()
        n.lier()
        n.a.moteur.verifier(n.b.numero, true)
        val ancienne = n.contactB.clePublique!!
        n.attendre(200)
        val nouvelle = Cles.nouvelles().publique
        n.a.moteur.recevoir(n.b.numero, Transport.BINAIRE, cle(nouvelle))
        assertArrayEquals("rien ne change sans l'utilisateur", ancienne, n.contactB.clePublique)
        assertTrue(n.contactB.cleChangee)
        assertEquals(1, n.a.clesChangees.size)
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Secret")!!
        assertTrue("rien ne part avant sa décision", n.a.s.transfertsDuMessage(id).isEmpty())
        val compteur = n.contactB.compteurEnvoi
        n.a.moteur.relier(n.b.numero)
        assertArrayEquals(nouvelle, n.contactB.clePublique)
        assertEquals(EtatContact.NON_VERIFIE, n.contactB.etat)
        assertEquals("le message en attente repart", 1, n.a.s.transfertsDuMessage(id).size)
        assertEquals("le compteur d'envoi ne recule jamais", compteur + 1, n.contactB.compteurEnvoi)
    }

    @Test fun nouvelleCleDUnContactNonVerifie() {
        val n = banc()
        n.lier()
        n.attendre(200)
        val nouvelle = Cles.nouvelles().publique
        val avant = n.a.envoyes
        repeat(5) { n.a.moteur.recevoir(n.b.numero, Transport.BINAIRE, cle(nouvelle)) }
        assertArrayEquals(nouvelle, n.contactB.clePublique)
        assertTrue(n.a.clesChangees.isEmpty())
        n.attendre(20)
        assertEquals("une seule réponse pour des clés répétées", avant + 1, n.a.envoyes)
    }

    @Test fun reinstallationChezLeDestinataire() {
        val n = banc()
        n.lier()
        n.attendre(60)
        // B réinstalle l'application : il a perdu ses contacts et sa clé.
        n.b.reinstaller(stockage("b2"))
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Toujours là ?")!!
        n.attendre(60)
        assertEquals("Toujours là ?", n.recusParB().single().texte)
        assertEquals(EtatMessage.RECU, n.a.s.message(id)!!.etat)
    }

    @Test fun suspensionPuisNouvelEchange() {
        val n = banc()
        n.lier()
        n.a.moteur.verifier(n.b.numero, false)
        assertEquals(EtatContact.SUSPENDU, n.contactB.etat)
        assertNull(n.a.moteur.envoyerTexte(n.b.numero, "non"))
        n.attendre(200)
        n.a.moteur.relier(n.b.numero)
        n.attendre(15)
        assertEquals(EtatContact.NON_VERIFIE, n.contactB.etat)
        n.a.moteur.envoyerTexte(n.b.numero, "oui")
        n.attendre(15)
        assertEquals("oui", n.recusParB().single().texte)
    }

    @Test fun leModeStandardNePassePas() {
        val n = banc()
        n.bloques = setOf(Transport.BINAIRE)
        n.a.moteur.ouvrir(n.b.numero, "B")
        n.a.moteur.envoyerTexte(n.b.numero, "Ordinaire")
        n.attendre(200)
        assertTrue("le texte est lisible dans l'application SMS", "Ordinaire" in n.b.smsLisibles)
        assertTrue(!n.contactB.peutEcrire)
        // « Vérifier à nouveau » essaie le mode suivant.
        n.a.moteur.relier(n.b.numero)
        n.attendre(30)
        assertEquals(Transport.UNICODE, n.contactB.transport)
        n.a.moteur.envoyerTexte(n.b.numero, "Par le secours")
        n.attendre(30)
        assertEquals("Par le secours", n.recusParB().last().texte)
    }

    @Test fun smsModifieRejete() {
        val n = banc()
        n.lier()
        n.saboter = { o -> o.copyOf().also { it[20] = (it[20] + 1).toByte() } }
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Allô")!!
        n.attendre(300)
        assertTrue(n.recusParB().isEmpty())
        assertEquals(EtatMessage.NON_CONFIRME, n.a.s.message(id)!!.etat)
    }

    /** Une voix de [secondes] s, telle que le protocole la voit. */
    private fun voix(secondes: Int, taille: Int) = Random(8).nextBytes(taille).also {
        val blocs = secondes * 1000 / Voix.BLOC_MS
        it[0] = 0x16
        it[1] = (blocs shr 8).toByte()
        it[2] = blocs.toByte()
    }

    @Test fun messageVocal() {
        for (t in Transport.entries) {
            val n = banc()
            n.lier()
            n.a.moteur.choisirTransport(n.b.numero, t)
            val octets = voix(12, 1500)
            val prevu = n.a.moteur.nbSmsVoix(n.contactB, octets.size)
            val avant = n.a.envoyes
            val id = n.a.moteur.envoyerVoix(n.b.numero, octets)!!
            n.attendre(120)
            assertTrue(n.a.envoyes - avant <= prevu)
            assertEquals(EtatMessage.RECU, n.a.s.message(id)!!.etat)
            val m = n.recusParB().single()
            assertEquals(Genre.VOIX, m.genre)
            assertEquals(12_000, m.duree)
            assertTrue(!m.clair)
            assertArrayEquals(octets, n.b.s.lireImage(m.image!!))
            n.a.moteur.supprimerPourTous(id)
            n.attendre(20)
            assertEquals(Changement.SUPPRIME, n.recusParB().single().changement)
            assertNull("le son est effacé de l'autre téléphone", n.b.s.lireImage(m.image!!))
        }
    }

    @Test fun messageVocalMalgreLesPertes() {
        val n = banc(perte = 0.1, graine = 5)
        n.lier()
        val octets = voix(30, 4200)
        n.a.moteur.envoyerVoix(n.b.numero, octets)
        n.attendre(600)
        assertArrayEquals(octets, n.b.s.lireImage(n.recusParB().single().image!!))
    }

    @Test fun messageVocalSansCle() {
        val n = banc()
        n.b.issue = Issue.REFUSE
        n.a.moteur.ouvrir(n.b.numero, "B")
        val octets = voix(5, 600)
        val prevu = n.a.moteur.nbSmsVoix(n.contactB, octets.size)
        val id = n.a.moteur.envoyerVoix(n.b.numero, octets)!!
        n.attendre(120)
        assertEquals(prevu, n.a.envoyes)
        assertEquals(EtatMessage.NON_CONFIRME, n.a.s.message(id)!!.etat)
        val m = n.recusParB().single()
        assertTrue(m.clair && m.genre == Genre.VOIX)
        assertArrayEquals(octets, n.b.s.lireImage(m.image!!))
    }

    @Test fun messageVocalRefuse() {
        val n = banc()
        n.lier()
        assertNull("ce ne sont pas des octets de voix", n.a.moteur.envoyerVoix(n.b.numero, ByteArray(500) { 5 }))
        assertNull("trop long pour un message", n.a.moteur.envoyerVoix(n.b.numero, voix(60, 9000)))
        // Un tiers glisse un message d'un autre genre dans une trame vocale.
        val clair = ByteArray(Transport.BINAIRE.capacite - TAILLE_CODE)
        clair[0] = 3
        clair[2] = 100
        val bloc = Lien.ouvert.sceller(TypeTrame.VOIX_CLAIR, 40, 1, clair)
        n.b.moteur.recevoir(n.a.numero, Transport.BINAIRE, Trame(TypeTrame.VOIX_CLAIR, 40, 0, 1, bloc).octets())
        assertTrue(n.recusParB().isEmpty())
    }

    @Test fun rejeuIgnoreApresSuppression() {
        val n = banc()
        n.lier()
        var copie: ByteArray? = null
        n.saboter = { o -> o.also { if (Trame.lire(it)?.type == TypeTrame.TXT) copie = it } }
        n.a.moteur.envoyerTexte(n.b.numero, "Allô")
        n.attendre(20)
        n.b.moteur.supprimerConversation(n.a.numero)
        n.b.moteur.recevoir(n.a.numero, Transport.BINAIRE, copie!!)
        assertTrue(n.recusParB().isEmpty())
    }

    @Test fun mesureDeLaLiaison() {
        val n = banc()
        n.lier()
        n.bloques = setOf(Transport.BINAIRE)
        val id = n.a.moteur.mesurer(n.b.numero, 10)!!
        n.attendre(400)
        val m = n.a.s.mesures().single { it.id == id }
        assertEquals(EtatMesure.TERMINEE, m.etat)
        val b = m.bilan!!
        assertEquals(1.0, b.pertes(Transport.BINAIRE), 0.0)
        assertEquals(10, b.lignes[Transport.UNICODE.ordinal].intacts)
        assertEquals(10, b.lignes[Transport.SIMPLE.ordinal].intacts)
        assertEquals(10, b.lignes[0].rafaleMax)
        assertEquals(Transport.UNICODE, b.conseille)
        assertEquals(b, n.b.s.mesures().single().bilan)
        assertEquals(1500L * 30, m.dureeEnvoi)
    }

    @Test fun mesureSansReponse() {
        val n = banc()
        n.lier()
        n.perte = 1.0
        n.a.moteur.mesurer(n.b.numero, 5)
        n.attendre(700)
        assertEquals(EtatMesure.SANS_REPONSE, n.a.s.mesures().single().etat)
    }
}
