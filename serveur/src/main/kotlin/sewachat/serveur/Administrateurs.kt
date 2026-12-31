package sewachat.serveur

import jakarta.servlet.FilterChain
import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import sewachat.protocole.hmac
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

/** D'où vient une demande : [adresse] est vide depuis la machine elle-même, [appareil] est la marque laissée par une connexion réussie. */
class Origine(val adresse: String?, val appareil: String?)

/** Les comptes de la plateforme de gestion. */
@Component
class Administrateurs(private val base: Base, private val reglages: Reglages, private val horloge: Horloge, private val journal: Journal) {
    private val hasard = SecureRandom()
    private val sessions = ConcurrentHashMap<String, SessionAdmin>()
    private val echecs = HashMap<String, MutableList<Instant>>()

    /** Le premier compte se crée avec un code que seule la machine du serveur affiche. */
    @Volatile private var installation: String? = null

    val aucun get() = base.jdbc.sql("SELECT count(*) FROM administrateur").query(Int::class.java).single() == 0

    @EventListener(ApplicationReadyEvent::class)
    fun annoncer() {
        if (aucun) LoggerFactory.getLogger(javaClass).info("Aucun administrateur. Code d'installation : {}", preparer())
    }

    private fun preparer() = installation ?: synchronized(this) { installation ?: aleatoire(9).also { installation = it } }

    fun installationPermise(code: String) = aucun && !bloque(LOCALE) && compter(LOCALE, MessageDigest.isEqual(code.trim().toByteArray(), preparer().toByteArray()))

    /** Rend null si tout est bon, sinon ce qui ne va pas. */
    fun installer(code: String, nom: String, motDePasse: String): String? {
        if (!installationPermise(code)) return "Code d’installation faux."
        if (nom.isBlank() || nom.length > 40) return "Écrivez votre nom."
        faiblesse(motDePasse, nom)?.let { return it }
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

    private class Compte(val id: Long, val nom: String, val empreinte: String, val sel: ByteArray)

    private fun compte(condition: String, valeur: Any): Compte? = base.jdbc.sql("SELECT * FROM administrateur WHERE $condition").param("v", valeur)
        .query { l, _ -> Compte(l.getLong("id_administrateur"), l.getString("nom"), l.getString("mot_de_passe"), l.getBytes("sel")) }.optional().orElse(null)

    private fun juste(motDePasse: String, c: Compte?) =
        MessageDigest.isEqual(empreinte(motDePasse, c?.sel ?: ByteArray(16)).toByteArray(), c?.empreinte.orEmpty().toByteArray())

    /** Rend le nom de la session, ou lève un [Refus]. La raison d'un mauvais mot de passe n'est pas précisée. */
    fun connecter(nom: String, motDePasse: String, o: Origine): String {
        if (bloque(o)) refuser("BLOQUE")
        val c = compte("lower(nom) = lower(:v)", nom.trim())
        // Le calcul est fait même sans compte : le temps de réponse ne dit pas si le nom existe.
        if (!compter(o, juste(motDePasse, c))) refuser(if (bloque(o)) "BLOQUE" else "IDENTIFIANTS")
        if (o.adresse != null && faiblesse(motDePasse, nom) != null) refuser("FAIBLE")
        val action = if (o.adresse == null) "Connexion" else if (connu(o)) "Connexion par Internet" else "Connexion par Internet, nouvel appareil"
        base.ecrire { maintenant -> journal.noter(c!!.id, action, "", maintenant) }
        return ouvrir(c!!)
    }

    private fun ouvrir(c: Compte): String {
        val session = aleatoire(32)
        sessions.values.removeAll { expiree(it) }
        sessions[session] = SessionAdmin(c.id, c.nom, aleatoire(24), horloge.maintenant())
        return session
    }

    /** Ferme toutes les sessions et oublie tous les appareils, puis en ouvre une nouvelle. */
    fun changer(s: SessionAdmin, ancien: String, nouveau: String, o: Origine): String {
        if (bloque(o)) refuser("BLOQUE")
        if (!compter(o, juste(ancien, compte("id_administrateur = :v", s.id)))) refuser("ANCIEN")
        faiblesse(nouveau, s.nom)?.let { throw Refus(HttpStatus.BAD_REQUEST, it) }
        val sel = octets(16)
        val empreinte = empreinte(nouveau, sel)
        base.ecrire { maintenant ->
            base.jdbc.sql("UPDATE administrateur SET mot_de_passe = :m, sel = :s WHERE id_administrateur = :id").param("m", empreinte).param("s", sel).param("id", s.id).update()
            journal.noter(s.id, "Changement du mot de passe", "", maintenant)
        }
        sessions.values.removeAll { it.id == s.id }
        return ouvrir(compte("id_administrateur = :v", s.id)!!)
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

    /** La marque d'un appareil déjà connecté. Elle n'ouvre rien : elle évite qu'un inconnu, par ses échecs, enferme l'administrateur dehors. */
    fun marque(id: Long): String = compte("id_administrateur = :v", id)!!.let { c ->
        "$id." + Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(reglages.secretNumeros, "SewaSMS appareil $id ${c.empreinte}".toByteArray()))
    }

    private fun connu(o: Origine): Boolean {
        val id = o.appareil?.substringBefore('.')?.toLongOrNull() ?: return false
        return compte("id_administrateur = :v", id) != null && MessageDigest.isEqual(marque(id).toByteArray(), o.appareil.toByteArray())
    }

    private fun source(o: Origine) = if (o.adresse == null) "locale" else if (connu(o)) "connu" else o.adresse

    /** Cinq échecs en un quart d'heure ferment la porte à leur auteur ; trente en une heure la ferment à tous les appareils inconnus. */
    fun bloque(o: Origine): Boolean = synchronized(echecs) {
        val maintenant = horloge.maintenant()
        echecs.values.removeAll { l -> l.removeAll { it < maintenant - Duration.ofHours(1) }; l.isEmpty() }
        val s = source(o)
        echecs[s].orEmpty().count { it > maintenant - Duration.ofMinutes(15) } >= 5 || s != "locale" && s != "connu" && echecs[INCONNUS].orEmpty().size >= 30
    }

    private fun compter(o: Origine, reussi: Boolean): Boolean = synchronized(echecs) {
        val s = source(o)
        if (reussi) echecs -= s
        else for (n in listOf(s, INCONNUS)) if (n != INCONNUS || s != "locale" && s != "connu") echecs.getOrPut(n) { ArrayList() } += horloge.maintenant()
        reussi
    }

    private fun expiree(s: SessionAdmin) = s.vue < horloge.maintenant() - Duration.ofMinutes(30)
    private fun octets(n: Int) = ByteArray(n).also { hasard.nextBytes(it) }
    private fun aleatoire(n: Int): String = Base64.getUrlEncoder().withoutPadding().encodeToString(octets(n))

    /** Un seul calcul à la fois : des essais en masse ne doivent pas occuper la machine. */
    @Synchronized
    private fun empreinte(motDePasse: String, sel: ByteArray): String = Base64.getEncoder().encodeToString(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(motDePasse.toCharArray(), sel, 600_000, 256)).encoded,
    )

    companion object {
        val LOCALE = Origine(null, null)
        private const val INCONNUS = "inconnus"
        private val COURANTS = Regex("12345|01234|azerty|qwerty|password|motdepasse|sewa|admin|bonjour|abcd", RegexOption.IGNORE_CASE)

        /** Ce qu'il faut dire d'un mot de passe trop facile à deviner, ou null. */
        fun faiblesse(motDePasse: String, nom: String): String? {
            val reste = motDePasse.replace(COURANTS, "").replace(nom.trim(), "", ignoreCase = true)
            return if (motDePasse.length < 8) "Le mot de passe doit avoir au moins 8 caractères."
            else if (reste.length < 6 || motDePasse.all { it.isDigit() } || motDePasse.lowercase().toSet().size < 5)
                "Ce mot de passe est trop facile à deviner. Trois mots sans rapport entre eux conviennent bien."
            else null
        }
    }
}

/**
 * Les pages de gestion répondent à la machine elle-même, atteinte par une liaison SSH, et à Internet
 * si [publique] donne le nom du site. Le premier compte ne se crée que depuis la machine.
 */
@Component
class AccesGestion(private val administrateurs: Administrateurs, @Value("\${sewasms.gestion-publique:}") private val publique: String) : OncePerRequestFilter() {
    override fun shouldNotFilter(q: HttpServletRequest) = !q.requestURI.startsWith("/gestion")

    override fun doFilterInternal(q: HttpServletRequest, r: HttpServletResponse, suite: FilterChain) {
        // Caddy ajoute cet en-tête à tout ce qui vient d'Internet. Le nom protège d'un site qui se ferait passer pour celui-ci.
        val adresse = q.getHeader("X-Forwarded-For")?.substringAfterLast(',')?.trim()
        val permis = if (adresse == null) q.getHeader("Forwarded") == null && q.serverName in LOCAUX
        else publique.isNotBlank() && q.serverName == publique && q.getHeader("X-Forwarded-Proto") == "https" && q.requestURI != "/gestion/installation"
        if (!permis) return r.sendError(404)
        q.setAttribute("origine", Origine(adresse, q.cookies?.firstOrNull { it.name == APPAREIL }?.value))
        if (adresse != null) r.setHeader("Strict-Transport-Security", "max-age=31536000")
        r.setHeader("X-Robots-Tag", "noindex, nofollow")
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
        const val APPAREIL = "sewasms_appareil"
        private val LOCAUX = setOf("localhost", "127.0.0.1")
        private val FICHIERS = Regex("/gestion/[a-z_]+\\.(css|svg|ttf|webp)")

        fun cookie(nom: String, valeur: String, duree: Int, o: Origine) = Cookie(nom, valeur).apply {
            isHttpOnly = true
            secure = o.adresse != null
            path = "/gestion"
            maxAge = duree
            setAttribute("SameSite", "Strict")
        }
    }
}
