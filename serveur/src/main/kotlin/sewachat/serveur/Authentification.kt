package sewachat.serveur

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import sewachat.protocole.LienServeur
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Le téléphone qui parle. [id] est vide tant que le serveur ne connaît pas sa clé. */
class Moi(val cle: ByteArray, val id: Long?, val active: Boolean) {
    /** Les actions réservées à une personne dont le numéro est vérifié. */
    val membre get() = if (active) id!! else refuser("NON_ACTIVE")
}

/** Vérifie la signature de chaque demande : le secret commun entre la clé du téléphone et celle du serveur. */
@Component
class Authentification(private val base: Base, private val reglages: Reglages, private val horloge: Horloge) : OncePerRequestFilter() {
    private val liens = Collections.synchronizedMap(object : LinkedHashMap<String, LienServeur>(256, 0.75f, true) {
        override fun removeEldestEntry(e: Map.Entry<String, LienServeur>) = size > 5000
    })
    private val compteurs = ConcurrentHashMap<String, AtomicInteger>()

    @Volatile private var minute = 0L

    override fun shouldNotFilter(q: HttpServletRequest) = !q.requestURI.startsWith("/v1/") || q.requestURI == "/v1/serveur"

    override fun doFilterInternal(q: HttpServletRequest, r: HttpServletResponse, suite: FilterChain) {
        val maintenant = horloge.maintenant()
        val corps = q.inputStream.readNBytes(CORPS_MAX + 1)
        if (corps.size > CORPS_MAX) return repondre(r, 413, "TROP_LONG")
        val cle = decoder(q.getHeader("Sewa-Cle"))?.takeIf { it.size == 32 } ?: return repondre(r, 403, "SIGNATURE")
        val signature = decoder(q.getHeader("Sewa-Signature")) ?: return repondre(r, 403, "SIGNATURE")
        val date = q.getHeader("Sewa-Date")?.toLongOrNull() ?: return repondre(r, 403, "SIGNATURE")
        if (abs(date - maintenant.toEpochMilli()) > ECART_MAX) {
            // L'horloge du téléphone est fausse : il recommence avec la nôtre.
            r.setHeader("Sewa-Date", maintenant.toEpochMilli().toString())
            return repondre(r, 403, "HEURE")
        }
        val nom = Base64.getEncoder().encodeToString(cle)
        val connu = liens[nom]
        val lien = connu ?: LienServeur.duServeur(reglages.cles, cle) ?: return repondre(r, 403, "SIGNATURE")
        val chemin = q.requestURI + (q.queryString?.let { "?$it" } ?: "")
        if (!lien.verifier(q.method, chemin, date, corps, signature)) return repondre(r, 403, "SIGNATURE")
        if (connu == null) liens[nom] = lien
        if (tropDeDemandes(nom, maintenant.epochSecond / 60)) return repondre(r, 429, "TROP_DE_DEMANDES")

        val moi = base.lire {
            base.jdbc.sql("SELECT id_membre, empreinte_numero IS NOT NULL AS active FROM membre WHERE cle_publique = :cle").param("cle", cle)
                .query { l, _ -> Moi(cle, l.getLong("id_membre"), l.getBoolean("active")) }.optional().orElse(Moi(cle, null, false))
        }
        moi.id?.let {
            base.jdbc.sql("UPDATE membre SET derniere_vue = :t WHERE id_membre = :id AND (derniere_vue IS NULL OR derniere_vue < :t - interval '20 seconds' OR dernier_reveil > derniere_vue)")
                .param("t", maintenant.sql()).param("id", it).update()
        }
        q.setAttribute("moi", moi)
        suite.doFilter(Relue(q, corps), r)
    }

    private fun tropDeDemandes(nom: String, m: Long): Boolean {
        if (m != minute) {
            minute = m
            compteurs.clear()
        }
        return compteurs.computeIfAbsent(nom) { AtomicInteger() }.incrementAndGet() > PAR_MINUTE
    }

    private fun decoder(s: String?): ByteArray? = try {
        s?.let { Base64.getDecoder().decode(it) }
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun repondre(r: HttpServletResponse, statut: Int, raison: String) {
        r.status = statut
        r.contentType = "application/json"
        r.writer.write("{\"erreur\":\"$raison\"}")
    }

    private class Relue(q: HttpServletRequest, private val corps: ByteArray) : HttpServletRequestWrapper(q) {
        override fun getInputStream(): ServletInputStream = object : ServletInputStream() {
            private val flux = ByteArrayInputStream(corps)
            override fun read() = flux.read()
            override fun read(b: ByteArray, d: Int, n: Int) = flux.read(b, d, n)
            override fun isFinished() = flux.available() == 0
            override fun isReady() = true
            override fun setReadListener(l: ReadListener) = throw UnsupportedOperationException()
        }
    }

    companion object {
        private const val CORPS_MAX = 256 * 1024
        private const val ECART_MAX = 5 * 60_000L
        private const val PAR_MINUTE = 120
    }
}
