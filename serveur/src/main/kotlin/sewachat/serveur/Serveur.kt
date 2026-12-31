package sewachat.serveur

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import sewachat.protocole.Cles
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.HexFormat

@SpringBootApplication
@ConfigurationPropertiesScan
class Serveur

fun main(args: Array<String>) {
    runApplication<Serveur>(*args)
}

@ConfigurationProperties("sewasms")
class Reglages(
    cleServeur: String,
    secretNumeros: String,
    val numerosAcceptes: java.util.regex.Pattern,
    val telephonesService: List<String> = emptyList(),
    val codesParJour: Int = 70,
) {
    val cles = Cles(secret(cleServeur))

    /** Rangé hors de la base : une copie volée de la base ne permet pas de retrouver les numéros. */
    val secretNumeros: ByteArray = secret(secretNumeros)

    private fun secret(hexadecimal: String): ByteArray =
        HexFormat.of().parseHex(hexadecimal).also { require(it.size == 32) { "Un secret fait 32 octets" } }
}

fun interface Horloge {
    fun maintenant(): Instant
}

@Configuration
@EnableScheduling
class Outils {
    @Bean fun horloge() = Horloge(Instant::now)
}

/** Une demande refusée. [raison] est un code que l'application traduit pour l'utilisateur. */
class Refus(val statut: HttpStatus, val raison: String) : RuntimeException(raison, null, false, false)

fun refuser(raison: String, statut: HttpStatus = HttpStatus.FORBIDDEN): Nothing = throw Refus(statut, raison)

/**
 * Toutes les écritures passent par un même verrou, et chacune lit l'heure après l'avoir obtenu.
 * Deux répartitions ne peuvent donc pas confier la même place, et un téléphone qui demande
 * « quoi de neuf depuis telle heure ? » ne manque rien.
 */
@Component
class Base(val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val horloge: Horloge) {
    private val transaction = TransactionTemplate(transactions)

    fun <T> ecrire(bloc: (Instant) -> T): T = dansTransaction("pg_advisory_xact_lock", bloc)
    fun <T> lire(bloc: (Instant) -> T): T = dansTransaction("pg_advisory_xact_lock_shared", bloc)

    @Suppress("UNCHECKED_CAST")
    private fun <T> dansTransaction(verrou: String, bloc: (Instant) -> T): T = transaction.execute {
        jdbc.sql("SELECT 1 FROM (SELECT $verrou(7391)) v").query(Int::class.java).single()
        bloc(horloge.maintenant())
    } as T
}

fun Instant.sql(): OffsetDateTime = atOffset(ZoneOffset.UTC)
fun ResultSet.instant(nom: String): Instant? = getObject(nom, OffsetDateTime::class.java)?.toInstant()
fun ResultSet.longOuNul(nom: String): Long? = getLong(nom).takeUnless { wasNull() }

fun <T : Any> JdbcClient.MappedQuerySpec<out T?>.tous(): List<T> = list().filterNotNull()
