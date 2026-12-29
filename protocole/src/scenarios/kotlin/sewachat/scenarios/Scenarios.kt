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

    @Test fun premierMessageSansRienAccepter() {
        val n = banc()
        n.a.moteur.ouvrir(n.b.numero, "B")
        n.attendre(20)
        assertEquals("ouvrir une conversation ne coûte rien", 0, n.a.envoyes)
        assertEquals(2, n.a.moteur.nbSmsTexte(n.contactB, "Bonjour"))
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Bonjour, le bus arrive à 17 h")!!
        n.a.moteur.envoyerTexte(n.b.numero, "Prends un parapluie")
        assertEquals(EtatMessage.ATTENTE, n.a.s.message(id)!!.etat)
        n.attendre(40)
        assertEquals(setOf("Bonjour, le bus arrive à 17 h", "Prends un parapluie"), n.recusParB().map { it.texte }.toSet())
        assertEquals(EtatMessage.RECU, n.a.s.message(id)!!.etat)
        assertEquals("une clé et deux textes", 3, n.a.envoyes)
        assertEquals("une clé et deux accusés", 3, n.b.envoyes)
        assertEquals(1, n.a.moteur.nbSmsTexte(n.contactB, "Bonjour"))
        // Dans l'autre sens, tout est déjà en place.
        n.b.moteur.envoyerTexte(n.a.numero, "Merci")
        n.attendre(20)
        assertEquals("Merci", n.a.s.messages(n.b.numero).last().texte)
    }

    @Test fun premierContactParUnePhoto() {
        val n = banc()
        n.bloques = setOf(Transport.BINAIRE)
        n.a.moteur.ouvrir(n.b.numero, "B")
        val image = Random(3).nextBytes(n.a.moteur.budget(n.contactB, Mode.APERCU))
        n.a.moteur.envoyerImage(n.b.numero, image, Mode.APERCU, Mode.NORMALE)
        n.attendre(260)
        val m = n.recusParB().single()
        assertArrayEquals(image, n.b.s.lireImage(m.image!!))
        assertEquals(Mode.APERCU, m.mode)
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
    }

    @Test fun personneNeRepond() {
        val n = banc()
        n.bloques = Transport.entries.toSet()
        n.a.moteur.ouvrir(n.b.numero, "B")
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Allô")!!
        n.attendre(1200)
        assertEquals("une clé par mode d'envoi, puis plus rien", 3, n.a.envoyes)
        assertTrue(n.a.moteur.sansReponse(n.contactB))
        assertEquals(EtatMessage.ATTENTE, n.a.s.message(id)!!.etat)
        n.bloques = emptySet()
        n.a.moteur.relier(n.b.numero)
        n.attendre(30)
        assertEquals("Allô", n.recusParB().single().texte)
    }

    @Test fun annulationAvantLaReponse() {
        val n = banc()
        n.bloques = Transport.entries.toSet()
        n.a.moteur.ouvrir(n.b.numero, "B")
        val id = n.a.moteur.envoyerTexte(n.b.numero, "Allô")!!
        n.attendre(20)
        n.a.moteur.annuler(id)
        n.attendre(600)
        assertEquals(EtatMessage.ANNULE, n.a.s.message(id)!!.etat)
        assertEquals("plus de relance sans message à envoyer", 1, n.a.envoyes)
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
        n.a.moteur.envoyerTexte(n.b.numero, "Par le secours")
        n.attendre(200)
        assertEquals(Transport.UNICODE, n.contactB.transport)
        assertEquals("Par le secours", n.recusParB().single().texte)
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
