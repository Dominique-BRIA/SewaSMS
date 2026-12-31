package sewachat.serveur

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import sewachat.liaison.*
import sewachat.liaison.Aide
import sewachat.liaison.Refus
import sewachat.protocole.*
import sewachat.scenarios.StockageMemoire
import java.io.IOException
import java.time.Duration

/** Le code de l'application face au vrai serveur : seuls Android et le réseau mobile sont remplacés. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ServeurTest.Temps::class)
class LiaisonTest {
    companion object {
        private var suite = 0

        @JvmStatic @DynamicPropertySource
        fun reglages(r: DynamicPropertyRegistry) {
            ServeurTest.reglages(r)
            r.add("sewasms.telephones-service") { "" }
        }
    }

    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var messages: Messages
    @Autowired lateinit var reglages: Reglages
    private val reseau = LinkedHashMap<String, Appareil>()

    @BeforeEach fun vider() {
        jdbc.sql("TRUNCATE membre, administrateur, reglage RESTART IDENTITY CASCADE").update()
    }

    inner class Appareil(val numero: String = "+2376${"%08d".format(50_000_000 + ++suite)}") : Hote, Evenements {
        val s = StockageMemoire()
        val cles = Cles.nouvelles()
        val repertoire = HashSet<String>()
        var credit = true
        var internet = true
        /** SMS partis de ce téléphone, relais compris. */
        var envoyes = 0
        val refus = ArrayList<String>()
        val taches = LinkedHashMap<Long, TacheRelais>()
        val journal = ArrayList<Envoi>()
        private val valeurs = HashMap<String, String>()

        /** L'horloge de ce téléphone est fausse : la liaison doit s'en arranger. */
        var retard = 0L
        private fun heure() = ServeurTest.maintenant.toEpochMilli() - retard
        private val registre = object : Registre {
            override fun taches() = taches.values.toList()
            override fun ajouter(t: TacheRelais) { taches[t.id] = t }
            override fun modifier(t: TacheRelais) { taches[t.id] = t }
            override fun supprimerTaches(ids: List<Long>) { taches -= ids.toSet() }
            override fun noter(e: Envoi) { journal += e }
            override fun envois(depuis: Long) = journal.filter { it.date >= depuis }
        }
        private val memoire = object : Memoire {
            override fun lire(nom: String) = valeurs[nom]
            override fun ecrire(nom: String, valeur: String?) { if (valeur == null) valeurs -= nom else valeurs[nom] = valeur }
        }
        private val client = Client({ "http://127.0.0.1:$port" }, cles, reglages.cles.publique, ::heure)
        val liaison = Liaison(client, cles, { moteur }, registre, memoire, this, ::heure)
        val moteur: Moteur = Moteur(s, cles, ::heure, this, object : Entourage {
            override val serveur get() = reglages.cles.publique
            override fun estProche(numero: String) = numero in repertoire
            override val enLigne get() = internet && liaison.enLigne
            override fun parInternet(numero: String) = enLigne
        })

        init { reseau[numero] = this }

        override fun contacts() = s.contacts()
        override fun estProche(numero: String) = numero in repertoire
        override fun carte() = CarteSim("1", "62401")
        override fun refus(numero: String, raison: String) { refus += raison }
        override fun relaisRecu(id: ByteArray) = liaison.noterRecu(id)
        override fun relaisAnnule(id: ByteArray) = liaison.noterAnnule(id)

        /** Tout ce que ce téléphone peut faire maintenant. */
        fun avancer() {
            while (true) {
                val sms = moteur.prochainSms() ?: break
                moteur.resultat(sms, emettre(sms))
            }
            while (true) {
                val sms = liaison.prochainRelais() ?: break
                liaison.resultatRelais(sms, emettre(sms))
            }
            if (internet) {
                liaison.pousser()
                liaison.ecouter(0)
            }
            moteur.echeances()
        }

        private fun emettre(sms: SmsSortant): Issue {
            if (!credit) return Issue.REFUSE
            envoyes++
            reseau[sms.numero]?.takeIf { sms.texte == null }?.moteur?.recevoir(numero, sms.transport, sms.octets)
            return Issue.ENVOYE
        }

        fun verifier() {
            val texte = liaison.demanderCode(numero)
            assertEquals(1, SmsOrdinaire.nombre(texte))
            assertTrue(liaison.estVerification(texte))
            liaison.verificationRecue(numero)
            assertTrue(liaison.active)
        }

        fun ecrire(vers: Appareil, texte: String) = moteur.envoyerTexte(vers.numero, texte)!!
        fun lus(de: Appareil) = s.messages(de.numero).filter { it.recu }.map { it.texte }
        fun etat(id: Long) = s.message(id)!!.etat
    }

    private fun tourner(tours: Int = 4, secondes: Long = 2) = repeat(tours) {
        for (a in reseau.values) a.avancer()
        ServeurTest.maintenant += Duration.ofSeconds(secondes)
        messages.echeances()
    }

    /** Deux personnes qui se connaissent et se sont déjà écrit. */
    private fun relier(a: Appareil, b: Appareil) {
        a.repertoire += b.numero
        b.repertoire += a.numero
        a.moteur.ouvrir(b.numero, "B")
        b.moteur.ouvrir(a.numero, "A")
        a.ecrire(b, "Bonjour")
        tourner(3)
        b.ecrire(a, "Bonjour")
        tourner(3)
        assertTrue(a.s.contact(b.numero)!!.peutEcrire && b.s.contact(a.numero)!!.peutEcrire)
    }

    @Test fun verifierSonNumero() {
        val a = Appareil().apply { retard = 3 * 3_600_000 }
        assertFalse(a.liaison.active)
        val texte = a.liaison.demanderCode(a.numero)
        assertFalse(a.liaison.estVerification("SewaSMS vérifie ce numéro : 12"))
        assertTrue(a.liaison.estVerification(texte))
        assertEquals("AUTRE_CARTE", assertThrows<Refus> { a.liaison.verificationRecue("+237600000001") }.raison)
        a.verifier()
        a.liaison.pousser()

        // Le même numéro, déclaré par un autre téléphone, est refusé tant que le premier est là.
        val b = Appareil()
        assertEquals("NUMERO_UTILISE", assertThrows<Refus> { b.liaison.demanderCode(a.numero) }.raison)
        ServeurTest.maintenant += Duration.ofMinutes(11)
        b.liaison.demanderCode(a.numero)
        b.liaison.verificationRecue(a.numero)
        assertTrue(b.liaison.active)
        // Le premier téléphone a perdu son numéro : il l'apprend et s'arrête.
        a.liaison.aider(Aide.FAMILLE, 50)
        a.liaison.pousser()
        assertFalse(a.liaison.active)
        assertEquals("NUMERO", assertThrows<Refus> { b.liaison.demanderCode("+33612345678") }.raison)
    }

    @Test fun messageRelayeParLaFamille() {
        val awa = Appareil()
        val bello = Appareil()
        val chantal = Appareil().apply { retard = -7_200_000 }
        relier(awa, bello)
        relier(awa, chantal)
        relier(bello, chantal)
        awa.verifier()
        chantal.verifier()
        chantal.liaison.aider(Aide.FAMILLE, 50)
        bello.internet = false
        tourner(3)
        assertTrue(awa.liaison.famille.all { it.reciproque })

        awa.credit = false
        val id = awa.ecrire(bello, "Je n'ai plus de crédit")
        // Chantal est en ligne, Bello non : Internet échoue, puis le SMS est refusé.
        tourner(4)
        assertEquals(EtatMessage.NON_ENVOYE, awa.etat(id))
        val (avantChantal, avantBello) = chantal.envoyes to bello.envoyes
        assertTrue(awa.moteur.peutConfier(awa.s.contact(bello.numero)!!, awa.s.message(id)!!))
        awa.moteur.confier(id)
        tourner(4)
        assertEquals("Je n'ai plus de crédit", bello.lus(awa).last())
        assertEquals(EtatMessage.RECU, awa.etat(id))
        assertEquals(avantChantal + 1, chantal.envoyes)
        assertEquals(avantBello + 1, bello.envoyes, "l'accusé, puisque Bello n'a pas Internet")
        assertTrue(chantal.taches.isEmpty(), "le numéro est effacé")
        assertTrue(chantal.journal.none { it.aide == bello.numero })
        assertEquals(1, chantal.liaison.compteurs(chantal.journal.last().sim).relayesJour)
        assertTrue(chantal.s.messages(awa.numero).none { "crédit" in it.texte })
    }

    @Test fun internetNeCouteAucunSms() {
        val a = Appareil()
        val b = Appareil()
        relier(a, b)
        a.verifier()
        b.verifier()
        tourner(3)
        val avant = a.envoyes + b.envoyes
        val id = a.ecrire(b, "Gratuit")
        tourner(3)
        assertEquals("Gratuit", b.lus(a).last())
        assertEquals(EtatMessage.RECU, a.etat(id))
        assertEquals(avant, a.envoyes + b.envoyes)

        // Internet coupé chez les deux : le SMS part comme d'habitude.
        a.internet = false
        b.internet = false
        val id2 = a.ecrire(b, "Par SMS")
        tourner(2)
        assertEquals("Par SMS", b.lus(a).last())
        assertEquals(EtatMessage.RECU, a.etat(id2))
        assertEquals(avant + 2, a.envoyes + b.envoyes)

        // B vient de se déconnecter, le serveur ne le sait pas encore : une demi-minute plus tard, le SMS part.
        a.internet = true
        b.internet = true
        tourner(2)
        b.internet = false
        a.ecrire(b, "En retard")
        tourner(25)
        assertEquals("En retard", b.lus(a).last())
        assertEquals(1, b.lus(a).count { it == "En retard" })
    }

    @Test fun limitesEtRefusDuTelephoneQuiAide() {
        val a = Appareil()
        val b = Appareil()
        val c = Appareil()
        relier(a, b)
        relier(a, c)
        relier(b, c)
        a.verifier()
        c.verifier()
        b.internet = false
        c.liaison.aider(Aide.FAMILLE, 1)
        tourner(3)
        a.credit = false
        fun confier(texte: String): Long {
            val id = a.ecrire(b, texte)
            tourner(3)
            assertTrue(a.moteur.confier(id))
            tourner(3)
            return id
        }
        assertEquals(EtatMessage.RECU, a.etat(confier("Un")))
        val deux = confier("Deux")
        assertEquals(EtatMessage.CONFIE, a.etat(deux), "la limite d'un SMS est atteinte")
        // C accepte davantage, mais n'a plus de crédit.
        c.liaison.aider(Aide.FAMILLE, 50)
        c.credit = false
        tourner(4)
        assertEquals(EtatMessage.CONFIE, a.etat(deux))
        c.credit = true
        tourner(3, 1000)
        tourner(4)
        assertEquals(EtatMessage.RECU, a.etat(deux))
        assertEquals("Deux", b.lus(a).last())

        // Retiré de la famille : plus de relais entre A et B.
        a.liaison.retirer(b.s.let { b.cles.publique })
        a.repertoire -= b.numero
        tourner(2)
        val trois = a.ecrire(b, "Trois")
        tourner(3)
        assertFalse(a.moteur.confier(trois))
    }

    @Test fun serveurInjoignable() {
        val a = Appareil()
        a.verifier()
        val mort = Client({ "http://127.0.0.1:1" }, a.cles, reglages.cles.publique) { 0 }
        assertThrows<IOException> { mort.envoyer("GET", "/v1/moi") }
        a.liaison.quitter()
        assertFalse(a.liaison.active)
        a.liaison.pousser()
    }

    @Test fun signalerEtContester() {
        val v = Appareil()
        val auteurs = List(3) { Appareil() }
        for (a in auteurs) relier(a, v)
        (auteurs + v).forEach { it.verifier() }
        tourner(3)
        for (a in auteurs) v.ecrire(a, "Envoie ton argent")
        tourner(3)
        for (a in auteurs) {
            val m = a.s.messages(v.numero).last { it.recu }
            assertEquals("Envoie ton argent", m.texte)
            a.liaison.signaler(v.cles.publique, "ESCROQUERIE", a.moteur.preuve(m.id))
        }
        assertEquals(3, jdbc.sql("SELECT count(*) FROM signalement WHERE preuve = 'VERIFIEE'").query(Int::class.java).single())
        assertEquals("DEJA_SIGNALE", assertThrows<Refus> { auteurs[0].liaison.signaler(v.cles.publique, "MENACE", null) }.raison)
        // Internet est refusé à la personne suspendue, mais ses SMS partent toujours.
        val id = v.ecrire(auteurs[0], "Encore")
        tourner(3)
        assertEquals(EtatMessage.RECU, v.etat(id))
        assertTrue(v.liaison.sanction!!.suspend)
        v.liaison.contester(v.liaison.sanction!!.id, "C'est une erreur")
        assertTrue(v.liaison.sanction!!.contestee)
    }
}
