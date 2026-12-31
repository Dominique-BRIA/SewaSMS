package sewachat.serveur

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Prévient les téléphones qui gardent une demande ouverte, et réveille les autres. Rien d'autre qu'un signal ne circule ici. */
@Component
class Reveil(private val jdbc: JdbcClient, private val firebase: Firebase) {
    private val attentes = ConcurrentHashMap<Long, MutableSet<CompletableFuture<Unit>>>()

    fun connecte(idMembre: Long) = attentes[idMembre]?.isNotEmpty() == true

    /** Vrai si un téléphone endormi peut être réveillé : il compte alors comme joignable. */
    val possible get() = firebase.actif

    /** Le signal part après l'enregistrement : le téléphone réveillé doit voir le changement. */
    fun prevenir(vararg membres: Long) = ensuite { membres.forEach(::signaler) }

    /** Comme [prevenir], mais un téléphone qui n'écoute pas est réveillé : à garder pour ce qui ne peut pas attendre. */
    fun reveiller(maintenant: Instant, vararg membres: Long) {
        val endormis = if (!possible) emptyList() else membres.filter { !connecte(it) }.mapNotNull { id ->
            // Un réveil resté sans réponse n'est pas répété aussitôt.
            jdbc.sql(
                """UPDATE membre SET dernier_reveil = :t WHERE id_membre = :id AND jeton_reveil IS NOT NULL
                   AND (dernier_reveil IS NULL OR dernier_reveil <= derniere_vue OR dernier_reveil < :t - interval '10 seconds') RETURNING jeton_reveil""",
            ).param("t", maintenant.sql()).param("id", id).query(String::class.java).optional().orElse(null)
        }
        ensuite {
            membres.forEach(::signaler)
            endormis.forEach(firebase::reveiller)
        }
    }

    private fun ensuite(bloc: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return bloc()
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = bloc()
        })
    }

    private fun signaler(idMembre: Long) {
        attentes[idMembre]?.toList()?.forEach { it.complete(Unit) }
    }

    /** Relit [lire] à chaque signal, jusqu'à ce que [suffit] soit vrai ou que le temps soit écoulé. */
    fun <T> attendre(idMembre: Long, duree: Duration, lire: () -> T, suffit: (T) -> Boolean): T {
        val fin = System.nanoTime() + duree.toNanos()
        while (true) {
            val signal = CompletableFuture<Unit>()
            attentes.compute(idMembre) { _, s -> (s ?: ConcurrentHashMap.newKeySet()).also { it += signal } }
            try {
                val r = lire()
                val reste = fin - System.nanoTime()
                if (suffit(r) || reste <= 0) return r
                try {
                    signal.get(reste, TimeUnit.NANOSECONDS)
                } catch (e: TimeoutException) {
                    return lire()
                }
            } finally {
                attentes.computeIfPresent(idMembre) { _, s -> s.also { it -= signal }.takeIf { it.isNotEmpty() } }
            }
        }
    }
}
