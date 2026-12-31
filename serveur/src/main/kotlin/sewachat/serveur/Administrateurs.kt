package sewachat.serveur

import jakarta.servlet.FilterChain
import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** [jeton] accompagne chaque formulaire : une autre page ne peut pas agir à la place de l'administrateur. */
class SessionAdmin(val id: Long, val nom: String, val jeton: String, @Volatile var vue: Instant)

/** Les comptes de la plateforme de gestion : un mot de passe suffit, car les pages ne sont joignables qu'avec la clé SSH de la machine. */
@Component
class Administrateurs(private val base: Base, private val horloge: Horloge, private val journal: Journal) {
    private val hasard = SecureRandom()
    private val sessions = ConcurrentHashMap<String, SessionAdmin>()
    private var echecs = 0
    private var bloqueJusqua = Instant.EPOCH

    /** Le premier compte se crée avec un code que seule la machine du serveur affiche. */
    @Volatile private var installation: String? = null

    val aucun get() = base.jdbc.sql("SELECT count(*) FROM administrateur").query(Int::class.java).single() == 0

    @EventListener(ApplicationReadyEvent::class)
    fun annoncer() {
        if (aucun) LoggerFactory.getLogger(javaClass).info("Aucun administrateur. Code d'installation : {}", preparer())
    }

    private fun preparer() = installation ?: synchronized(this) { installation ?: aleatoire(9).also { installation = it } }

    fun installationPermise(code: String) = aucun && !bloque && compter(MessageDigest.isEqual(code.trim().toByteArray(), preparer().toByteArray()))

    /** Rend null si tout est bon, sinon ce qui ne va pas. */
    fun installer(code: String, nom: String, motDePasse: String): String? {
        if (!installationPermise(code)) return "Code d’installation faux."
        if (nom.isBlank() || nom.length > 40) return "Écrivez votre nom."
        if (motDePasse.length < 8) return "Le mot de passe doit avoir au moins 8 caractères."
        val sel = octets(16)
        val empreinte = empreinte(motDePasse, sel)
        base.ecrire { maintenant ->
            if (!aucun) return@ecrire
            val id = base.jdbc.sql("INSERT INTO administrateur(nom, mot_de_passe, sel) VALUES (:n, :m, :s) RETURNING id_administrateur")
                .param("n", nom.trim()).param("m", empreinte).param("s", sel).query(Long::class.java).single()
            journal.noter(id, "Création du compte", "", maintenant)
        }
        installation = null
        return null
    }

    /** Rend le nom de la session, ou null. La raison d'un refus n'est pas précisée. */
    fun connecter(nom: String, motDePasse: String): String? {
        if (bloque) return null
        class Compte(val id: Long, val nom: String, val empreinte: String, val sel: ByteArray)
        val c = base.jdbc.sql("SELECT * FROM administrateur WHERE lower(nom) = lower(:n)").param("n", nom.trim())
            .query { l, _ -> Compte(l.getLong("id_administrateur"), l.getString("nom"), l.getString("mot_de_passe"), l.getBytes("sel")) }.optional().orElse(null)
        // Le calcul est fait même sans compte : le temps de réponse ne dit pas si le nom existe.
        val juste = MessageDigest.isEqual(empreinte(motDePasse, c?.sel ?: ByteArray(16)).toByteArray(), c?.empreinte.orEmpty().toByteArray())
        if (!compter(juste)) return null
        base.ecrire { maintenant -> journal.noter(c!!.id, "Connexion", "", maintenant) }
        val session = aleatoire(32)
        sessions.values.removeAll { expiree(it) }
        sessions[session] = SessionAdmin(c!!.id, c.nom, aleatoire(24), horloge.maintenant())
        return session
    }

    fun session(nom: String?): SessionAdmin? {
        val s = sessions[nom ?: return null] ?: return null
        if (expiree(s)) {
            sessions -= nom
            return null
        }
        return s.also { it.vue = horloge.maintenant() }
    }

    fun deconnecter(nom: String?) { nom?.let { sessions -= it } }

    val bloque get() = synchronized(this) { horloge.maintenant() < bloqueJusqua }

    /** Cinq échecs à la suite : plus aucun essai pendant un quart d'heure. */
    private fun compter(reussi: Boolean): Boolean = synchronized(this) {
        if (reussi) echecs = 0
        else if (++echecs >= 5) {
            echecs = 0
            bloqueJusqua = horloge.maintenant() + Duration.ofMinutes(15)
        }
        reussi
    }

    private fun expiree(s: SessionAdmin) = s.vue < horloge.maintenant() - Duration.ofMinutes(30)
    private fun octets(n: Int) = ByteArray(n).also { hasard.nextBytes(it) }
    private fun aleatoire(n: Int): String = Base64.getUrlEncoder().withoutPadding().encodeToString(octets(n))

    private fun empreinte(motDePasse: String, sel: ByteArray): String = Base64.getEncoder().encodeToString(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(motDePasse.toCharArray(), sel, 600_000, 256)).encoded,
    )
}

/** Les pages de gestion ne répondent qu'à la machine elle-même, atteinte par une liaison chiffrée, jamais à Internet. */
@Component
class AccesGestion(private val administrateurs: Administrateurs) : OncePerRequestFilter() {
    override fun shouldNotFilter(q: HttpServletRequest) = !q.requestURI.startsWith("/gestion")

    override fun doFilterInternal(q: HttpServletRequest, r: HttpServletResponse, suite: FilterChain) {
        // Caddy ajoute cet en-tête à tout ce qui vient d'Internet. Le nom protège d'un site qui se ferait passer pour cette machine.
        if (q.getHeader("X-Forwarded-For") != null || q.getHeader("Forwarded") != null || q.serverName !in LOCAUX) return r.sendError(404)
        r.setHeader("Content-Security-Policy", "default-src 'none'; style-src 'self'; font-src 'self'; img-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        r.setHeader("X-Content-Type-Options", "nosniff")
        r.setHeader("Referrer-Policy", "no-referrer")
        if (FICHIERS.matches(q.requestURI)) return suite.doFilter(q, r)
        r.setHeader("Cache-Control", "no-store")
        val session = administrateurs.session(q.cookies?.firstOrNull { it.name == COOKIE }?.value)
        q.setAttribute("session", session)
        val ouverte = q.requestURI in listOf("/gestion/connexion", "/gestion/installation")
        when {
            session == null && !ouverte -> r.sendRedirect("/gestion/connexion")
            session != null && q.method != "GET" && !MessageDigest.isEqual(session.jeton.toByteArray(), q.getParameter("jeton").orEmpty().toByteArray()) -> r.sendError(403)
            else -> suite.doFilter(q, r)
        }
    }

    companion object {
        const val COOKIE = "sewasms_gestion"
        private val LOCAUX = setOf("localhost", "127.0.0.1")
        private val FICHIERS = Regex("/gestion/[a-z_]+\\.(css|svg|ttf|webp)")

        fun cookie(session: String, duree: Int) = Cookie(COOKIE, session).apply {
            isHttpOnly = true
            path = "/gestion"
            maxAge = duree
            setAttribute("SameSite", "Strict")
        }
    }
}
