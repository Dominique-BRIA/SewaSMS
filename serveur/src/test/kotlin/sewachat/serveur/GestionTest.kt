package sewachat.serveur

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
import org.springframework.test.util.ReflectionTestUtils
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Les pages de gestion, telles qu'un navigateur les voit. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ServeurTest.Temps::class)
class GestionTest {
    companion object {
        @JvmStatic @DynamicPropertySource
        fun reglages(r: DynamicPropertyRegistry) {
            ServeurTest.reglages(r)
            r.add("sewasms.telephones-service") { "" }
        }
    }

    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var administrateurs: Administrateurs
    @Autowired lateinit var regles: Regles

    class Page(val statut: Int, val texte: String, val vers: String?)

    private val client = HttpClient.newBuilder().cookieHandler(java.net.CookieManager()).build()
    private var jeton = ""
    private val motDePasse = "un bon mot de passe"
    private var secret = ByteArray(0)

    private fun aller(chemin: String, champs: Map<String, String>? = null, entetes: Map<String, String> = emptyMap(), hote: String = "127.0.0.1"): Page {
        val q = HttpRequest.newBuilder(URI("http://$hote:$port$chemin"))
        for ((n, v) in entetes) q.header(n, v)
        if (champs != null) q.header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(champs.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }))
        val r = client.send(q.build(), HttpResponse.BodyHandlers.ofString())
        Regex("name=\"jeton\" value=\"([^\"]+)\"").find(r.body())?.let { jeton = it.groupValues[1] }
        return Page(r.statusCode(), r.body(), r.headers().firstValue("Location").orElse(null))
    }

    private fun agir(chemin: String, vararg champs: Pair<String, String>) = aller(chemin, mapOf("jeton" to jeton) + champs).also { check(it.statut == 302) { "$chemin ${it.statut} ${it.texte.take(300)}" } }
    private fun code() = Administrateurs.code(secret, ServeurTest.maintenant.epochSecond / 30)
    private fun compter(q: String) = jdbc.sql(q).query(Int::class.java).single()!!

    @BeforeEach fun vider() {
        jdbc.sql("TRUNCATE membre, administrateur, reglage RESTART IDENTITY CASCADE").update()
        regles.oublier()
        ReflectionTestUtils.setField(administrateurs, "echecs", 0)
        ServeurTest.maintenant += Duration.ofMinutes(20)
    }

    private fun installer() {
        administrateurs.annoncer()
        val installation = (ReflectionTestUtils.getField(administrateurs, "installation") as Pair<*, *>).first as String
        assertEquals("/gestion/installation", aller("/gestion/connexion").vers?.substringAfter(":$port"))
        assertTrue("Code d’installation faux" in aller("/gestion/installation", mapOf("installation" to "autre")).texte)
        secret = administrateurs.secretInstallation(installation)!!
        val p = aller("/gestion/installation", mapOf("installation" to installation))
        assertTrue("data:image/svg+xml;base64," in p.texte)
        val champs = mapOf("installation" to installation, "nom" to "Dominique", "motDePasse" to motDePasse, "code" to code())
        assertTrue("12 caractères" in aller("/gestion/installation", champs + ("motDePasse" to "court")).texte)
        assertTrue("Code temporaire faux" in aller("/gestion/installation", champs + ("code" to "000")).texte)
        assertEquals(302, aller("/gestion/installation", champs).statut)
        assertEquals(1, compter("SELECT count(*) FROM administrateur"))
        assertNull(administrateurs.secretInstallation(installation), "un seul premier compte")
    }

    private fun connecter() {
        installer()
        ServeurTest.maintenant += Duration.ofSeconds(60)
        assertEquals(302, aller("/gestion/connexion", mapOf("nom" to "dominique", "motDePasse" to motDePasse, "code" to code())).statut)
        assertEquals(200, aller("/gestion/signalements").statut)
    }

    private fun membre(): Long = jdbc.sql("INSERT INTO membre(cle_publique) VALUES (:c) RETURNING id_membre").param("c", sewachat.protocole.Cles.nouvelles().publique).query(Long::class.java).single()!!

    private fun signalement(auteur: Long, vise: Long, motif: String, texte: String? = null, preuve: String = "VERIFIEE") {
        jdbc.sql("INSERT INTO signalement(id_auteur, id_vise, motif, copie, preuve, date) VALUES (:a, :v, :m, :c, :p, :t)").param("a", auteur).param("v", vise).param("m", motif)
            .param("c", texte?.let { byteArrayOf(1) + it.toByteArray() }, java.sql.Types.BINARY).param("p", preuve).param("t", ServeurTest.maintenant.sql()).update()
    }

    @Test fun invisibleDepuisInternet() {
        for (c in listOf("/gestion", "/gestion/connexion", "/gestion/style.css")) {
            assertEquals(404, aller(c, entetes = mapOf("X-Forwarded-For" to "41.0.0.1")).statut)
        }
        assertEquals(200, aller("/gestion/style.css").statut)
        assertEquals(200, aller("/gestion/outfit.ttf").statut)
        assertEquals(200, aller("/gestion/ic_launcher.webp").statut)
        assertTrue(aller("/gestion/journal").vers!!.endsWith("/gestion/connexion"))
    }

    @Test fun connexionProtegee() {
        installer()
        val bon = mapOf("nom" to "Dominique", "motDePasse" to motDePasse)
        val premier = code()
        assertTrue("Connexion refusée" in aller("/gestion/connexion", bon + ("code" to premier)).texte, "le code de l'installation ne sert plus")
        ServeurTest.maintenant += Duration.ofSeconds(60)
        repeat(3) { assertTrue("Connexion refusée" in aller("/gestion/connexion", bon + ("motDePasse" to "faux $it") + ("code" to code())).texte) }
        assertTrue("Trop d’essais" in aller("/gestion/connexion", bon + ("nom" to "autre") + ("code" to code())).texte)
        assertTrue("Trop d’essais" in aller("/gestion/connexion", bon + ("code" to code())).texte, "même avec les bons identifiants")
        ServeurTest.maintenant += Duration.ofMinutes(16)
        assertEquals(302, aller("/gestion/connexion", bon + ("code" to code())).statut)
        assertEquals(200, aller("/gestion/journal").statut)
        // Un formulaire sans jeton est refusé, et une session oubliée se ferme.
        assertEquals(403, aller("/gestion/reglages", mapOf("raison" to "x")).statut)
        ServeurTest.maintenant += Duration.ofMinutes(31)
        assertEquals(302, aller("/gestion/journal").statut)
    }

    @Test fun deciderEtLever() {
        connecter()
        val (a, b, c) = List(3) { membre() }
        val vise = membre()
        signalement(a, vise, "MENACE", "Si tu ne payes pas, <b>tu vas voir</b>")
        signalement(b, vise, "AUTRE", null, "ABSENTE")
        signalement(c, a, "INDESIRABLE", "Promo", "NON_VERIFIEE")
        var p = aller("/gestion/signalements").texte
        assertTrue("2 à examiner" in p && "Membre $vise" in p && "2 personnes" in p)
        assertTrue("&lt;b&gt;tu vas voir" in p, "le texte d'un inconnu ne devient jamais du HTML")
        assertTrue("Message authentique" in p && "Sans message joint" in p && "Aucune sanction jusqu’ici." in p)

        agir("/gestion/membres/$vise", "decision" to "SUSPENDRE_30", "raison" to " ")
        assertTrue("Écrivez une raison" in aller("/gestion/signalements").texte)
        assertEquals(0, compter("SELECT count(*) FROM sanction"))
        agir("/gestion/membres/$vise", "decision" to "SUSPENDRE_30", "raison" to "Menaces répétées")
        assertTrue("1 à examiner" in aller("/gestion/signalements").texte)
        p = aller("/gestion/sanctions").texte
        assertTrue("Menaces répétées" in p && "Dominique" in p)
        // Bloquer remplace la suspension.
        agir("/gestion/membres/$vise", "decision" to "BLOQUER", "raison" to "Encore")
        assertEquals(1, compter("SELECT count(*) FROM sanction WHERE date_fin IS NULL OR date_fin > '${ServeurTest.maintenant}'"))
        assertTrue("Sans fin" in aller("/gestion/sanctions").texte)
        ServeurTest.maintenant += Duration.ofSeconds(1)
        val id = compter("SELECT id_sanction::int FROM sanction WHERE type = 'BLOCAGE'")
        agir("/gestion/sanctions/$id/levee", "raison" to "Erreur")
        assertTrue("Aucune sanction en cours" in aller("/gestion/sanctions").texte)
        assertTrue("Blocage" in aller("/gestion/sanctions?passees=true").texte)
        agir("/gestion/membres/$a", "decision" to "AVERTIR", "raison" to "Attention")
        agir("/gestion/membres/$b", "decision" to "CLASSER", "raison" to "Rien")
        assertTrue("Aucun signalement à examiner" in aller("/gestion/signalements").texte)
        val j = aller("/gestion/journal").texte
        for (x in listOf("Suspension du membre $vise, 30 jours", "Blocage du membre $vise", "Sanction du membre $vise levée", "Avertissement au membre $a", "Connexion")) assertTrue(x in j, x)
        assertEquals(302, agir("/gestion/deconnexion").statut)
        assertEquals(302, aller("/gestion/journal").statut)
    }

    @Test fun contestationEtReglages() {
        connecter()
        val vise = membre()
        signalement(membre(), vise, "MENACE", "Bonjour")
        val sanction = jdbc.sql("INSERT INTO sanction(id_membre, type, raison, date_debut, date_fin) VALUES (:m, 'PROVISOIRE', 'Signalé', :t, :f) RETURNING id_sanction").param("m", vise)
            .param("t", ServeurTest.maintenant.sql()).param("f", (ServeurTest.maintenant + Duration.ofDays(7)).sql()).query(Long::class.java).single()!!
        jdbc.sql("UPDATE signalement SET id_sanction = :s").param("s", sanction).update()
        jdbc.sql("INSERT INTO contestation(id_sanction, texte, date) VALUES (:s, 'C''était pour rire', :t)").param("s", sanction).param("t", ServeurTest.maintenant.sql()).update()
        ServeurTest.maintenant += Duration.ofSeconds(5)
        val p = aller("/gestion/contestations").texte
        assertTrue("Suspension automatique jusqu’au" in p && "Voir le signalement" in p && "1 sans réponse" in p)
        agir("/gestion/contestations/1", "reponse" to "La suspension est levée.", "lever" to "true")
        assertTrue("Aucune contestation sans réponse" in aller("/gestion/contestations").texte)
        assertEquals(0, compter("SELECT count(*) FROM signalement WHERE date_decision IS NULL"))
        assertEquals("La suspension est levée.", jdbc.sql("SELECT reponse FROM contestation WHERE date_reponse IS NOT NULL").query(String::class.java).single())

        val valeurs = Regle.entries.associate { it.name to it.valeur.toString() }
        assertTrue("SMS par heure" in aller("/gestion/reglages").texte)
        fun regler(vararg v: Pair<String, String>) = agir("/gestion/reglages", *(valeurs + v).toList().toTypedArray())
        regler("PAR_HEURE" to "100", "raison" to "x")
        assertTrue("hors des limites" in aller("/gestion/reglages").texte)
        assertEquals(20, regles[Regle.PAR_HEURE])
        regler("PAR_HEURE" to "10", "SEUIL" to "4", "raison" to "Prudence")
        assertEquals(10, regles[Regle.PAR_HEURE])
        assertEquals(4, regles[Regle.SEUIL])
        assertTrue("Réglage : SMS par heure, de 20 à 10" in aller("/gestion/journal").texte)
        assertEquals(2, compter("SELECT count(*) FROM reglage"))
    }
}
