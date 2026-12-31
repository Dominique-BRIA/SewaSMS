package sewachat.serveur

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Réveille un téléphone endormi par le service de notification d'Android. Le signal est vide :
 * Google apprend seulement que ce téléphone a été réveillé, et le téléphone vient chercher le reste ici.
 */
@Component
class Firebase(
    @Value("\${sewasms.firebase:}") fichier: String,
    @Value("\${sewasms.firebase-adresse:https://fcm.googleapis.com}") private val adresse: String,
    private val jdbc: JdbcClient,
    private val json: JsonMapper,
) {
    private class Compte(val projet: String, val nom: String, val cle: String, val jetons: String)

    private val journal = LoggerFactory.getLogger(javaClass)
    private val compte = fichier.takeIf { it.isNotBlank() }?.let(::File)?.let { f ->
        if (f.canRead()) json.readTree(f).let { Compte(it["project_id"].asString(), it["client_email"].asString(), it["private_key"].asString(), it["token_uri"].asString()) }
        else null.also { journal.warn("Compte Firebase illisible : les téléphones endormis ne seront pas réveillés") }
    }
    private val client by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build() }
    private val fils = Executors.newVirtualThreadPerTaskExecutor()
    private var acces: Pair<String, Instant>? = null

    val actif get() = compte != null

    fun reveiller(jeton: String) {
        val c = compte ?: return
        fils.execute {
            try {
                envoyer(c, jeton)
            } catch (e: Exception) {
                journal.warn("Réveil impossible : {}", e.toString())
            }
        }
    }

    private fun envoyer(c: Compte, jeton: String) {
        val message = mapOf("message" to mapOf("token" to jeton, "data" to mapOf("nouvelles" to "1"), "android" to mapOf("priority" to "HIGH", "ttl" to "30s", "collapse_key" to "nouvelles")))
        val r = client.send(
            HttpRequest.newBuilder(URI("$adresse/v1/projects/${c.projet}/messages:send")).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer ${autorisation(c)}").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(message))).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        when (r.statusCode()) {
            200 -> return
            // L'application a été désinstallée.
            404 -> jdbc.sql("UPDATE membre SET jeton_reveil = NULL WHERE jeton_reveil = :j").param("j", jeton).update()
            401 -> synchronized(this) { acces = null }
        }
        if (r.statusCode() != 404) journal.warn("Réveil refusé : {}", r.statusCode())
    }

    /** Échange la clé du compte contre une autorisation d'une heure. */
    @Synchronized
    private fun autorisation(c: Compte): String {
        val maintenant = Instant.now()
        acces?.takeIf { it.second > maintenant }?.let { return it.first }
        val demande = b64(json.writeValueAsBytes(mapOf("alg" to "RS256", "typ" to "JWT"))) + "." + b64(
            json.writeValueAsBytes(mapOf("iss" to c.nom, "scope" to "https://www.googleapis.com/auth/firebase.messaging", "aud" to c.jetons,
                "iat" to maintenant.epochSecond, "exp" to maintenant.epochSecond + 3600)),
        )
        val cle = c.cle.lines().filter { !it.startsWith("-----") }.joinToString("")
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(cle))))
            update(demande.toByteArray())
            b64(sign())
        }
        val r = client.send(
            HttpRequest.newBuilder(URI(c.jetons)).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=$demande.$signature")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        check(r.statusCode() == 200) { "autorisation refusée, ${r.statusCode()}" }
        val o = json.readTree(r.body())
        return o["access_token"].asString().also { acces = it to maintenant.plusSeconds(o["expires_in"].asLong() - 300) }
    }

    private fun b64(o: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(o)
}
