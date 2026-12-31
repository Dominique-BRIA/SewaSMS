package sewachat.serveur

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import sewachat.protocole.*
import java.time.Duration
import java.time.Instant
import kotlin.concurrent.thread

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ServeurTest.Temps::class)
class ServeurTest {
    @TestConfiguration
    class Temps {
        @Bean @Primary fun horlogeEssai() = Horloge { maintenant }
    }

    companion object {
        @Volatile var maintenant: Instant = Instant.parse("2027-01-10T08:00:00Z")
        val service: Cles = Cles.nouvelles()
        private var suite = 0

        @JvmStatic @DynamicPropertySource
        fun reglages(r: DynamicPropertyRegistry) {
            r.add("spring.datasource.url") { System.getenv("SEWASMS_BASE_ESSAIS") ?: "jdbc:postgresql://127.0.0.1:5432/sewasms_test" }
            r.add("spring.datasource.password") { System.getenv("SEWASMS_BASE_ESSAIS_MDP") ?: "sewasms" }
            r.add("sewasms.cle-serveur") { "11".repeat(32) }
            r.add("sewasms.secret-numeros") { "22".repeat(32) }
            r.add("sewasms.telephones-service") { Telephone.b64(service.publique) }
            r.add("sewasms.codes-par-jour") { 100_000 }
            // Les essais font avancer le temps eux-mêmes.
            r.add("sewasms.echeances") { 86_400_000 }
            r.add("sewasms.menage") { 86_400_000 }
        }
    }

    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var messages: Messages
    @Autowired lateinit var reglages: Reglages

    @BeforeEach fun vider() {
        jdbc.sql("TRUNCATE membre, administrateur, reglage RESTART IDENTITY CASCADE").update()
    }

    private fun passer(secondes: Long) {
        maintenant += Duration.ofSeconds(secondes)
        messages.echeances()
    }

    private fun telephone(numero: String = "+2376${"%08d".format(++suite)}", cles: Cles = Cles.nouvelles()) = Telephone(port, reglages.cles.publique, numero, { maintenant }, cles)
    private val standard by lazy { telephone("+237699999999", service) }

    private fun code(t: Telephone): String {
        standard.envoyer("GET", "/v1/moi")
        if (compter("SELECT count(*) FROM membre WHERE cle_publique = :c", service.publique) == 0)
            jdbc.sql("INSERT INTO membre(cle_publique) VALUES (:c)").param("c", service.publique).update()
        t.envoyer("POST", "/v1/activation", mapOf("numero" to t.numero)).ok()
        val c = standard.nouvelles()["codes"].single { it["numero"].asString() == t.numero }
        assertEquals(1, SmsOrdinaire.nombre(c["texte"].asString()))
        return Regex("\\d{6}").find(c["texte"].asString())!!.value
    }

    private fun activer(vararg t: Telephone) = t.forEach { it.envoyer("POST", "/v1/activation/code", mapOf("code" to code(it))).ok() }

    /** Un membre actif, qui a rencontré [proches]. */
    private fun membre(vararg proches: Telephone) = telephone().also { m ->
        proches.forEach { m.rencontrer(it) }
        activer(m)
        m.declarer()
        proches.forEach { if (actif(it)) it.declarer() }
    }

    private fun actif(t: Telephone) = compter("SELECT count(*) FROM membre WHERE cle_publique = :c AND empreinte_numero IS NOT NULL", t.cles.publique) == 1
    private fun compter(sql: String, c: ByteArray? = null) = jdbc.sql(sql).let { if (c == null) it else it.param("c", c) }.query(Int::class.java).single()!!

    /** Bello n'a pas Internet : le serveur ne le connaît que par son attestation. */
    private fun awaEtBello(): Pair<Telephone, Telephone> {
        val bello = telephone()
        val awa = telephone()
        awa.rencontrer(bello)
        activer(awa)
        val f = awa.declarer().single()
        assertTrue(f["reciproque"].asBoolean())
        assertFalse(f["active"].asBoolean())
        return awa to bello
    }

    // ------------------------------------------------------------------ Authentification et activation

    @Test fun signatures() {
        val t = telephone()
        assertEquals(200, t.envoyer("GET", "/v1/moi").statut)
        assertEquals("SIGNATURE", t.envoyer("GET", "/v1/moi", signature = ByteArray(32)).erreur)
        assertEquals("HEURE", t.envoyer("GET", "/v1/moi", date = maintenant.toEpochMilli() - 600_000).erreur)
        assertEquals("NON_ACTIVE", t.envoyer("PUT", "/v1/cartes", emptyList<Any>()).erreur)
        assertEquals("NON_ACTIVE", t.envoyer("PUT", "/v1/famille", mapOf("proches" to emptyList<Any>())).erreur)
        assertEquals(400, t.envoyer("POST", "/v1/activation", mapOf("autre" to 1)).statut)
        assertEquals(413, t.envoyer("POST", "/v1/activation", mapOf("numero" to "x".repeat(300_000))).statut)
    }

    @Test fun activation() {
        val t = telephone()
        assertEquals("NUMERO", t.envoyer("POST", "/v1/activation", mapOf("numero" to "+33612345678")).erreur)
        val bon = code(t)
        val faux = if (bon == "000000") "000001" else "000000"
        assertEquals("CODE_FAUX", t.envoyer("POST", "/v1/activation/code", mapOf("code" to faux)).erreur)
        t.envoyer("POST", "/v1/activation/code", mapOf("code" to bon)).ok()
        assertTrue(t.envoyer("GET", "/v1/moi").ok()!!["active"].asBoolean())
        val base = jdbc.sql("SELECT encode(empreinte_numero, 'escape') FROM membre WHERE cle_publique = :c").param("c", t.cles.publique).query(String::class.java).single()!!
        assertFalse(t.numero.drop(4) in base, "le numéro n'est pas gardé")

        val u = telephone()
        val sien = code(u)
        repeat(5) { u.envoyer("POST", "/v1/activation/code", mapOf("code" to if (sien == "000000") "000001" else "000000")) }
        assertEquals("CODE_EXPIRE", u.envoyer("POST", "/v1/activation/code", mapOf("code" to sien)).erreur, "cinq essais au plus")
        repeat(2) { code(u) }
        assertEquals("TROP_DE_CODES", u.envoyer("POST", "/v1/activation", mapOf("numero" to u.numero)).erreur)
        assertTrue(t.nouvelles()["codes"].isEmpty, "un téléphone ordinaire ne voit pas les codes")
    }

    // ------------------------------------------------------------------ Famille

    @Test fun familleReciproque() {
        val chantal = telephone()
        val awa = telephone()
        awa.rencontrer(chantal, reciproque = false)
        activer(awa)
        assertFalse(awa.declarer().single()["reciproque"].asBoolean(), "Chantal n'a pas Awa dans ses contacts")
        activer(chantal)
        chantal.repertoire += awa.numero
        chantal.declarer()
        val f = awa.envoyer("GET", "/v1/famille").ok()!!.single()
        assertTrue(f["reciproque"].asBoolean())
        val attestation = Telephone.octets(f["attestation"])

        // Chantal la retire : l'ancienne preuve ne la fait pas revenir.
        maintenant += Duration.ofSeconds(5)
        chantal.envoyer("PUT", "/v1/famille", mapOf("proches" to emptyList<Any>(), "retires" to listOf(awa.cles.publique))).ok()
        val apres = awa.envoyer("PUT", "/v1/famille", mapOf("proches" to listOf(mapOf("cle" to chantal.cles.publique, "attestation" to attestation)))).ok()!!.single()
        assertFalse(apres["reciproque"].asBoolean())
    }

    @Test fun fausseAttestation() {
        val bello = telephone()
        val awa = telephone()
        awa.rencontrer(bello, reciproque = false)
        activer(awa)
        val inventee = LienServeur.duTelephone(awa.cles, reglages.cles.publique)!!.attester(awa.cles.publique, maintenant.toEpochMilli())
        val f = awa.envoyer("PUT", "/v1/famille", mapOf("proches" to listOf(mapOf("cle" to bello.cles.publique, "attestation" to inventee)))).ok()!!.single()
        assertFalse(f["reciproque"].asBoolean())
        assertEquals("PAS_PROCHE", awa.envoyer("POST", "/v1/relais", mapOf("destinataire" to bello.cles.publique, "nombre" to 1)).erreur)
    }

    // ------------------------------------------------------------------ Relais

    @Test fun relaisParUnProcheCommun() {
        val (awa, bello) = awaEtBello()
        val tante = membre(awa, bello)
        // La tante a déclaré Bello, et son attestation prouve l'inverse.
        tante.aider("FAMILLE")
        val texte = "Peux-tu passer à la pharmacie ? ".repeat(12)
        val (id, d, r) = awa.confier(bello, texte)
        assertEquals("CONFIE", r.ok()!!["etat"].asString())
        assertEquals(0, compter("SELECT count(*) FROM enveloppe"), "un proche commun a déjà le numéro")
        awa.moteur.suivre(awa.moteur.aConfier().single().id, SuiviRelais.CONFIE)
        val numeros = tante.relayer(bello)
        assertEquals(d.aEnvoyer, numeros.size)
        assertEquals(texte, bello.dernier(awa).texte)
        assertEquals("ENVOYE", awa.etat(d))
        // L'accusé de Bello arrive à Awa par SMS ; elle prévient le serveur, qui efface tout le contenu.
        bello.vider { o, t -> awa.moteur.recevoir(bello.numero, t, o) }
        assertEquals(EtatMessage.RECU, awa.s.message(id)!!.etat)
        awa.recu(d)
        assertEquals(0, compter("SELECT count(*) FROM fragment"))
        assertEquals(1, compter("SELECT count(*) FROM message_relaye WHERE etat = 'RECU'"))
    }

    @Test fun laFamillePuisLesInconnus() {
        val (awa, bello) = awaEtBello()
        val oncle = membre(awa).also { it.aider("FAMILLE", limite = 4) }
        val inconnu = membre().also { it.aider("TOUS") }
        val timide = membre().also { it.aider("FAMILLE") }
        val (_, d, r) = awa.confier(bello, "Le mariage est déplacé à samedi. ".repeat(20))
        assertEquals("CONFIE", r.ok()!!["etat"].asString())
        assertTrue(d.aEnvoyer > 4)
        assertEquals(4, oncle.relayer(bello).size, "la famille d'abord, dans sa limite")
        assertEquals(d.aEnvoyer - 4, inconnu.relayer(bello).size)
        assertTrue(timide.nouvelles()["taches"].isEmpty, "il n'aide que sa famille")
        assertEquals("Le mariage est déplacé à samedi. ".repeat(20), bello.dernier(awa).texte)
    }

    @Test fun relaisMuetRemplace() {
        val (awa, bello) = awaEtBello()
        val muet = membre(awa, bello).also { it.aider("FAMILLE") }
        val (_, d, r) = awa.confier(bello, "Bonjour. ".repeat(60))
        r.ok()
        assertEquals(d.aEnvoyer, muet.nouvelles()["taches"].size())
        val secours = membre(awa, bello).also { it.aider("FAMILLE") }
        passer(45)
        assertTrue(secours.nouvelles()["taches"].isEmpty, "trop tôt : 45 s, plus 2,1 s par SMS")
        passer(30)
        val taches = secours.nouvelles()["taches"]
        assertEquals(d.aEnvoyer, taches.size())
        val rangs = taches.toList().map { Telephone.octets(it["sms"])[3].toInt() }
        assertTrue(rangs.count { it >= d.aEnvoyer } == d.k, "des fragments nouveaux d'abord")
        secours.relayer(bello)
        assertEquals("ENVOYE", awa.etat(d))
        assertEquals("Bonjour. ".repeat(60), bello.dernier(awa).texte)
    }

    @Test fun relaisQuiRefuse() {
        val (awa, bello) = awaEtBello()
        val premier = membre(awa, bello).also { it.aider("FAMILLE", limite = 60) }
        val second = membre(awa).also { it.aider("FAMILLE") }
        val (_, d, r) = awa.confier(bello, "Bonjour")
        r.ok()
        assertEquals(1, premier.relayer(bello, envoyer = false).size)
        assertEquals(listOf(bello.numero), second.relayer(bello), "remplacé aussitôt")
        assertEquals("ENVOYE", awa.etat(d))
    }

    @Test fun limitesRespectees() {
        val (awa, bello) = awaEtBello()
        val tante = membre(awa, bello).also { it.aider("FAMILLE", limite = 50, relayes = 48) }
        assertEquals("ATTENTE", awa.confier(bello, "Bonjour. ".repeat(60)).third.ok()!!["etat"].asString())
        assertTrue(tante.nouvelles()["taches"].isEmpty)
        tante.aider("FAMILLE", limite = 50)
        passer(5)
        assertEquals(6, tante.nouvelles()["taches"].size(), "envoyé dès que la place existe")

        // 20 SMS par heure : la suite attend, puis part.
        val long = awa.confier(bello, "Bonjour. ".repeat(240)).second
        assertTrue(long.aEnvoyer > 14)
        tante.depuis = maintenant.toEpochMilli()
        assertEquals(14, compter("SELECT count(*) FROM attribution") - 6)
        repeat(3) { tante.depuis = 0; tante.relayer(bello); maintenant += Duration.ofMinutes(61); tante.nouvelles(); passer(1) }
        assertEquals("Bonjour. ".repeat(240), bello.dernier(awa).texte)
        val parHeure = jdbc.sql("SELECT max(n) FROM (SELECT (SELECT count(*) FROM attribution y WHERE y.date_confiee > x.date_confiee - interval '1 hour' AND y.date_confiee <= x.date_confiee) AS n FROM attribution x) v")
            .query(Int::class.java).single()!!
        assertTrue(parHeure <= Entraide.PAR_HEURE)
    }

    @Test fun trenteSmsParJourPourLesInconnus() {
        val (awa, bello) = awaEtBello()
        repeat(4) { membre().aider("TOUS") }
        val texte = "Bonjour. ".repeat(130)
        val premier = awa.confier(bello, texte)
        assertEquals("CONFIE", premier.third.ok()!!["etat"].asString())
        val n = premier.second.aEnvoyer
        assertTrue(n in 11..15)
        assertEquals("CONFIE", awa.confier(bello, texte).third.ok()!!["etat"].asString())
        val troisieme = awa.confier(bello, texte)
        assertEquals("ATTENTE", troisieme.third.ok()!!["etat"].asString())
        assertFalse(awa.proposer(bello, troisieme.second).ok()!!["possible"].asBoolean())
        assertEquals(2 * n, compter("SELECT count(*) FROM attribution WHERE distance = 2"))
    }

    @Test fun porteeEtOperateur() {
        val awa = telephone()
        val bello = telephone()
        awa.rencontrer(bello)
        activer(awa, bello)
        awa.declarer()
        bello.declarer()
        bello.aider("NON", reseau = "62402")
        maintenant += Duration.ofMinutes(2)
        val sansPortee = membre(awa, bello).also { it.aider("FAMILLE", reseau = "62401", portee = listOf("62401")) }
        assertFalse(awa.proposer(bello, awa.preparer(bello)).ok()!!["possible"].asBoolean())
        val etranger = membre(awa, bello).also { it.aider("FAMILLE", reseau = "20801") }
        val autre = membre(awa, bello).also { it.aider("FAMILLE", reseau = "62401") }
        val meme = membre(awa, bello).also { it.aider("FAMILLE", reseau = "62402", limite = 10) }
        maintenant += Duration.ofMinutes(2)
        assertEquals("CONFIE", awa.confier(bello, "Bonjour").third.ok()!!["etat"].asString())
        assertEquals(1, meme.nouvelles()["taches"].size(), "le même opérateur d'abord")
        for (t in listOf(sansPortee, etranger, autre)) assertTrue(t.nouvelles()["taches"].isEmpty)
    }

    private fun Telephone.preparer(vers: Telephone): Depot {
        val id = moteur.envoyerTexte(vers.numero, "x")!!
        vider(Issue.REFUSE)
        moteur.confier(id)
        val t = moteur.aConfier().single { it.idMessage == id }
        return moteur.depot(t.id)!!.also { moteur.annuler(id) }
    }

    // ------------------------------------------------------------------ Internet

    @Test fun parInternet() {
        val bello = telephone()
        val awa = telephone()
        awa.rencontrer(bello)
        activer(awa, bello)
        awa.declarer()
        val tante = membre(awa, bello).also { it.aider("FAMILLE") }
        // Bello garde une demande ouverte : il est prévenu aussitôt.
        var recu = 0
        val attente = thread {
            for (m in bello.nouvelles(attendre = 15)["boite"]) {
                m["fragments"].forEach { bello.moteur.recevoir("", Transport.BINAIRE, Telephone.octets(it)) }
                recu++
            }
        }
        Thread.sleep(700)
        val debut = System.nanoTime()
        val (_, d, r) = awa.confier(bello, "Par Internet", relais = true)
        assertEquals("DEPOSE", r.ok()!!["etat"].asString())
        attente.join(10_000)
        assertTrue(System.nanoTime() - debut < 5_000_000_000)
        assertEquals(1, recu)
        assertEquals("Par Internet", bello.dernier(awa).texte)
        bello.recu(d)
        assertEquals("RECU", awa.etat(d))
        passer(60)
        assertTrue(tante.nouvelles()["taches"].isEmpty, "aucun SMS n'est parti")
    }

    @Test fun internetSansReponse() {
        val bello = telephone()
        val awa = telephone()
        awa.rencontrer(bello)
        activer(awa, bello)
        awa.declarer()
        val tante = membre(awa, bello).also { it.aider("FAMILLE") }
        bello.nouvelles()
        val seul = awa.confier(bello, "Internet seulement", relais = false)
        val aide = awa.confier(bello, "Avec l'entraide", relais = true)
        assertEquals("DEPOSE", seul.third.ok()!!["etat"].asString())
        passer(29)
        assertTrue(tante.nouvelles()["taches"].isEmpty)
        passer(2)
        assertEquals("EXPIRE", awa.etat(seul.second), "l'expéditeur enverra le SMS lui-même")
        assertEquals("CONFIE", awa.etat(aide.second))
        assertEquals(1, tante.relayer(bello).size)
        maintenant += Duration.ofMinutes(5)
        assertEquals("EXPIRE", awa.confier(bello, "Il est déconnecté", relais = false).third.ok()!!["etat"].asString())
    }

    // ------------------------------------------------------------------ Dépôt

    @Test fun depotRepeteAnnuleOuFaux() {
        val (awa, bello) = awaEtBello()
        val tante = membre(awa, bello).also { it.aider("FAMILLE") }
        val (_, d, r) = awa.confier(bello, "Bonjour")
        r.ok()
        assertEquals("CONFIE", awa.deposer(bello, d).ok()!!["etat"].asString(), "la réponse s'était perdue")
        assertEquals(1, compter("SELECT count(*) FROM attribution"))
        assertEquals(404, tante.envoyer("POST", "/v1/messages/${Telephone.hex(d.id)}/complement", mapOf("nombre" to 1)).statut)
        awa.envoyer("DELETE", "/v1/messages/${Telephone.hex(d.id)}").ok()
        assertTrue(tante.nouvelles()["taches"].isEmpty)
        assertEquals(0, compter("SELECT count(*) FROM fragment"))
        val faux = Depot(ByteArray(16), d.destinataire, d.k, d.aEnvoyer, d.engagement, d.fragments.drop(1))
        assertEquals("MESSAGE", awa.deposer(bello, faux).erreur)
    }

    @Test fun complementEtConservation() {
        val (awa, bello) = awaEtBello()
        val tante = membre(awa, bello).also { it.aider("FAMILLE") }
        val (_, d, r) = awa.confier(bello, "Bonjour. ".repeat(60))
        r.ok()
        tante.relayer(bello)
        assertEquals("ENVOYE", awa.etat(d))
        val chemin = "/v1/messages/${Telephone.hex(d.id)}/complement"
        assertEquals("CONFIE", awa.envoyer("POST", chemin, mapOf("nombre" to 2)).ok()!!["etat"].asString())
        tante.depuis = maintenant.toEpochMilli()
        assertEquals(2, tante.relayer(bello).size)
        repeat(2) { awa.envoyer("POST", chemin, mapOf("nombre" to 60)) }
        assertEquals("RESERVE_EPUISEE", awa.envoyer("POST", chemin, mapOf("nombre" to 1)).erreur)

        passer(48 * 3600)
        assertEquals("EXPIRE", awa.etat(d))
        assertEquals(0, compter("SELECT count(*) FROM fragment"))
        maintenant += Duration.ofDays(29)
        messages.menage()
        assertEquals(0, compter("SELECT count(*) FROM message_relaye"))
    }

    // ------------------------------------------------------------------ Signalements

    private fun signaler(auteur: Telephone, vise: Telephone, joindre: Boolean = true, faux: Boolean = false): Telephone.Reponse {
        val p = auteur.moteur.preuve(auteur.dernier(vise).id)!!
        return auteur.envoyer("POST", "/v1/signalements", mapOf(
            "contact" to vise.cles.publique, "message" to p.idDepot, "motif" to "MENACE",
            "copie" to if (joindre) (if (faux) p.contenu + 65 else p.contenu) else null, "cle" to if (joindre) p.cle else null,
        ))
    }

    @Test fun troisSignalementsSuspendent() {
        val awa = telephone()
        val proches = List(3) { telephone() }
        proches.forEach { awa.rencontrer(it) }
        activer(awa)
        awa.declarer()
        val inconnu = membre().also { it.aider("TOUS") }
        val depots = proches.map { p -> awa.confier(p, "Menace").also { it.third.ok() }.second }
        proches.forEach { p ->
            // Un relais voit les tâches de tout le monde : il n'envoie ici que celle de ce destinataire.
            val t = inconnu.nouvelles()["taches"].first { Enveloppe.ouvrir(inconnu.cles, Telephone.octets(it["message"]), Telephone.octets(it["enveloppe"])) == p.numero }
            p.moteur.recevoir(inconnu.numero, Transport.UNICODE, Telephone.octets(t["sms"]))
        }
        assertEquals(3, depots.size)
        assertEquals("NON_ACTIVE", signaler(proches[0], awa).erreur, "il faut un numéro vérifié")
        activer(*proches.toTypedArray())
        signaler(proches[0], awa).ok()
        assertEquals("DEJA_SIGNALE", signaler(proches[0], awa).erreur)
        signaler(proches[1], awa, faux = true).ok()
        assertTrue(awa.envoyer("GET", "/v1/moi").ok()!!["sanction"].isNull)
        signaler(proches[2], awa, joindre = false).ok()
        assertEquals(listOf("VERIFIEE", "NON_VERIFIEE", "ABSENTE"), jdbc.sql("SELECT preuve FROM signalement ORDER BY id_signalement").query(String::class.java).list())

        val s = awa.envoyer("GET", "/v1/moi").ok()!!["sanction"]
        assertEquals("PROVISOIRE", s["type"].asString())
        assertEquals(maintenant.plus(Duration.ofDays(7)).toEpochMilli(), s["fin"].asLong())
        assertEquals("SANCTIONNE", awa.envoyer("POST", "/v1/relais", mapOf("destinataire" to proches[0].cles.publique, "nombre" to 1)).erreur)
        awa.aider("TOUS")
        proches[0].declarer()
        proches[1].rencontrer(proches[0])
        proches[1].declarer()
        proches[0].declarer()
        jdbc.sql("UPDATE carte_sim SET aide = 'NON' WHERE id_sim = :s").param("s", inconnu.sim).update()
        maintenant += Duration.ofSeconds(61)
        awa.nouvelles()
        assertEquals("ATTENTE", proches[0].confier(proches[1], "Bonjour").third.ok()!!["etat"].asString(), "une personne sanctionnée n'aide plus")

        // Elle réinstalle l'application : la sanction suit son numéro.
        val neuf = telephone(awa.numero)
        activer(neuf)
        val s2 = neuf.envoyer("GET", "/v1/moi").ok()!!["sanction"]
        assertEquals(s["id"].asLong(), s2["id"].asLong())
        val chemin = "/v1/sanctions/${s["id"].asLong()}/contestation"
        assertEquals("DEJA_CONTESTEE", proches[0].envoyer("POST", chemin, mapOf("texte" to "Pas la mienne")).erreur)
        neuf.envoyer("POST", chemin, mapOf("texte" to "C'est une erreur")).ok()
        assertEquals("DEJA_CONTESTEE", neuf.envoyer("POST", chemin, mapOf("texte" to "Encore")).erreur)
        maintenant += Duration.ofDays(7)
        assertTrue(neuf.envoyer("GET", "/v1/moi").ok()!!["sanction"].isNull)
    }

    @Test fun signalerSansMessageRecu() {
        val (awa, bello) = awaEtBello()
        activer(bello)
        assertEquals("AUCUN_MESSAGE", bello.envoyer("POST", "/v1/signalements", mapOf("contact" to awa.cles.publique, "motif" to "AUTRE")).erreur)
        assertEquals("MESSAGE", bello.envoyer("POST", "/v1/signalements", mapOf("contact" to awa.cles.publique, "motif" to "JALOUSIE")).erreur)
    }

    // ------------------------------------------------------------------ Changement de téléphone

    @Test fun reinstallation() {
        val (awa, bello) = awaEtBello()
        val tante = membre(awa, bello)
        assertEquals(3, compter("SELECT count(*) FROM membre WHERE cle_publique <> :c", service.publique))
        val neuf = telephone(tante.numero)
        // Awa échange d'abord des clés avec le nouveau téléphone : le serveur le découvre par son attestation.
        maintenant += Duration.ofMinutes(1)
        neuf.rencontrer(awa)
        awa.declarer()
        activer(neuf)
        neuf.declarer()
        assertEquals(3, compter("SELECT count(*) FROM membre WHERE cle_publique <> :c", service.publique), "le même membre, avec sa nouvelle clé")
        assertTrue(neuf.envoyer("GET", "/v1/famille").ok()!!.single()["reciproque"].asBoolean())
        assertEquals("NON_ACTIVE", tante.envoyer("PUT", "/v1/cartes", emptyList<Any>()).erreur)
    }
}
