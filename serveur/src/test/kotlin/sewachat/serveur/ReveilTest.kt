package sewachat.serveur

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import sewachat.protocole.hmac
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Duration
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Le réveil des téléphones endormis, face à un faux service de notification. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ServeurTest.Temps::class)
class ReveilTest {
    companion object {
        private val json = jacksonObjectMapper()
        private val cles = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        /** Les jetons réveillés, et ce que Google a pu lire. */
        private val reveils = LinkedBlockingQueue<Pair<String, String>>()
        @Volatile private var autorisations = 0
        @Volatile private var desinstalle = ""

        private val google = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/jetons") { e ->
                val corps = URLDecoder.decode(e.requestBody.readAllBytes().decodeToString(), "UTF-8")
                val (tete, contenu, signature) = corps.substringAfter("assertion=").split('.')
                val bon = Signature.getInstance("SHA256withRSA").run {
                    initVerify(cles.public)
                    update("$tete.$contenu".toByteArray())
                    verify(Base64.getUrlDecoder().decode(signature))
                } && json.readTree(Base64.getUrlDecoder().decode(contenu))["iss"].asString() == "serveur@essai"
                autorisations++
                val r = """{"access_token":"acces","expires_in":3600}""".toByteArray()
                e.sendResponseHeaders(if (bon) 200 else 400, r.size.toLong())
                e.responseBody.use { it.write(r) }
            }
            createContext("/v1/projects/essai/messages:send") { e ->
                val corps = e.requestBody.readAllBytes().decodeToString()
                val jeton = json.readTree(corps)["message"]["token"].asString()
                val statut = if (e.requestHeaders.getFirst("Authorization") != "Bearer acces") 401 else if (jeton == desinstalle) 404 else 200
                e.sendResponseHeaders(statut, -1)
                e.close()
                reveils += jeton to corps
            }
            start()
        }

        @JvmStatic @DynamicPropertySource
        fun reglages(r: DynamicPropertyRegistry) {
            ServeurTest.reglages(r)
            val adresse = "http://127.0.0.1:${google.address.port}"
            val compte = Files.createTempFile("compte", ".json").also { it.toFile().deleteOnExit() }
            val pem = "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(cles.private.encoded)}\n-----END PRIVATE KEY-----\n"
            Files.write(compte, json.writeValueAsBytes(mapOf("project_id" to "essai", "client_email" to "serveur@essai", "private_key" to pem, "token_uri" to "$adresse/jetons")))
            r.add("sewasms.firebase") { compte.toString() }
            r.add("sewasms.firebase-adresse") { adresse }
        }
    }

    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var messages: Messages
    @Autowired lateinit var reglages: Reglages
    private var suite = 0

    @BeforeEach fun vider() {
        jdbc.sql("TRUNCATE membre, administrateur, reglage RESTART IDENTITY CASCADE").update()
        reveils.clear()
        desinstalle = ""
    }

    private fun passer(secondes: Long) {
        ServeurTest.maintenant += Duration.ofSeconds(secondes)
        messages.echeances()
    }

    /** Un membre dont le numéro est vérifié. */
    private fun membre(vararg proches: Telephone) = Telephone(port, reglages.cles.publique, "+2376${"%08d".format(70_000_000 + ++suite)}", { ServeurTest.maintenant }).also { m ->
        jdbc.sql("INSERT INTO membre(cle_publique, empreinte_numero) VALUES (:c, :e)").param("c", m.cles.publique).param("e", hmac(reglages.secretNumeros, m.numero.toByteArray())).update()
        proches.forEach { m.rencontrer(it) }
        m.declarer()
        proches.forEach { it.declarer() }
    }

    private fun jeton(t: Telephone, jeton: String?) = t.envoyer("PUT", "/v1/reveil", mapOf("jeton" to jeton)).ok()
    private fun reveille() = reveils.poll(5, TimeUnit.SECONDS)
    private fun personne() = assertNull(reveils.poll(300, TimeUnit.MILLISECONDS))
    private fun etat(r: Telephone.Reponse) = r.ok()!!["etat"].asString()

    @Test fun messageVersUnTelephoneEndormi() {
        val awa = membre()
        val bello = membre(awa)
        passer(3600)
        // Bello n'a pas donné d'adresse : personne à réveiller, Awa enverra un SMS.
        assertEquals("EXPIRE", etat(awa.confier(bello, "Un", relais = false).third))
        personne()

        jeton(bello, "jeton-bello")
        passer(3600)
        val (_, d, r) = awa.confier(bello, "Bonsoir Bello", relais = false)
        assertEquals("DEPOSE", etat(r))
        val (qui, corps) = reveille()!!
        assertEquals("jeton-bello", qui)
        assertFalse("Bonsoir" in corps || awa.numero in corps || bello.numero in corps)
        assertTrue("\"HIGH\"" in corps)
        ServeurTest.maintenant += Duration.ofSeconds(4)
        assertEquals(1, bello.nouvelles()["boite"].size())
        bello.recu(d)
        assertEquals("RECU", awa.etat(d))

        // Bello vient d'être vu : il est réveillé de nouveau, avec la même autorisation.
        passer(120)
        assertEquals("DEPOSE", etat(awa.confier(bello, "Encore", relais = false).third))
        assertNotNull(reveille())
        assertEquals(1, autorisations)

        // Il n'a plus Internet. Awa attend une fois, puis ses messages partent tout de suite en SMS.
        passer(31)
        assertEquals("EXPIRE", etat(awa.confier(bello, "Toujours là ?", relais = false).third))
        personne()
        bello.nouvelles()
        passer(120)
        assertEquals("DEPOSE", etat(awa.confier(bello, "De retour", relais = false).third))
        assertNotNull(reveille())
    }

    @Test fun volontaireEndormi() {
        val awa = membre()
        val bello = membre(awa)
        val chantal = membre(awa, bello)
        chantal.aider("FAMILLE")
        passer(3 * 3600)
        // Sans adresse, un volontaire muet depuis des heures n'est pas sollicité.
        assertEquals("ATTENTE", etat(awa.confier(bello, "Un").third))
        jeton(chantal, "jeton-chantal")
        passer(3 * 3600)
        val (_, d, r) = awa.confier(bello, "Je n'ai plus de crédit")
        assertEquals("CONFIE", etat(r))
        assertEquals("jeton-chantal", reveille()!!.first)
        ServeurTest.maintenant += Duration.ofSeconds(5)
        assertTrue(bello.numero in chantal.relayer(bello))
        assertEquals("ENVOYE", awa.etat(d))
    }

    @Test fun adresseRetiree() {
        fun adresses() = jdbc.sql("SELECT count(jeton_reveil) FROM membre").query(Int::class.java).single()
        val awa = membre()
        val bello = membre(awa)
        jeton(bello, "a")
        // La même adresse ne désigne qu'un téléphone.
        jeton(awa, "a")
        assertEquals(1, adresses())
        jeton(awa, null)
        assertEquals(0, adresses())
        assertEquals("JETON", bello.envoyer("PUT", "/v1/reveil", mapOf("jeton" to "x".repeat(5000))).erreur)

        // Application désinstallée : Google le dit, l'adresse est oubliée.
        jeton(bello, "b")
        desinstalle = "b"
        passer(600)
        awa.confier(bello, "Un", relais = false)
        assertNotNull(reveille())
        for (i in 1..50) if (adresses() == 0) break else Thread.sleep(50)
        assertEquals(0, adresses())
    }
}
