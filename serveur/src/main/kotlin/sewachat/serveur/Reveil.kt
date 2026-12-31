package sewachat.serveur

import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Prévient les téléphones qui gardent une demande ouverte. Rien d'autre qu'un signal ne circule ici. */
@Component
class Reveil {
    private val attentes = ConcurrentHashMap<Long, MutableSet<CompletableFuture<Unit>>>()

    fun connecte(idMembre: Long) = attentes[idMembre]?.isNotEmpty() == true

    /** Le signal part après l'enregistrement : le téléphone réveillé doit voir le changement. */
    fun prevenir(vararg membres: Long) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return membres.forEach(::signaler)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = membres.forEach(::signaler)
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
