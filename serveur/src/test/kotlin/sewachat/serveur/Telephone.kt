package sewachat.serveur

import sewachat.protocole.*
import sewachat.scenarios.StockageMemoire
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.HexFormat
import java.util.UUID

/** Un téléphone d'essai : le vrai moteur de l'application, et le vrai chemin vers le serveur. */
class Telephone(private val port: Int, private val serveur: ByteArray, val numero: String, private val heure: () -> Instant, val cles: Cles = Cles.nouvelles()) {
    val s = StockageMemoire()
    val repertoire = HashSet<String>()
    val sim: UUID = UUID.randomUUID()
    val moteur = Moteur(s, cles, { heure().toEpochMilli() }, entourage = object : Entourage {
        override val serveur get() = this@Telephone.serveur
        override fun estProche(numero: String) = numero in repertoire
        override val enLigne get() = false
        override fun parInternet(numero: String) = false
    })
    private val lien = LienServeur.duTelephone(cles, serveur)!!
    var depuis = 0L

    class Reponse(val statut: Int, val corps: JsonNode?) {
        val erreur: String? get() = corps?.get("erreur")?.asString()
        fun ok(): JsonNode? = corps.also { check(statut == 200) { "$statut $erreur" } }
    }

    fun envoyer(methode: String, chemin: String, corps: Any? = null, date: Long = heure().toEpochMilli(), signature: ByteArray? = null): Reponse {
        val o = corps?.let { json.writeValueAsBytes(it) } ?: ByteArray(0)
        val q = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$chemin")).timeout(Duration.ofSeconds(20))
            .method(methode, HttpRequest.BodyPublishers.ofByteArray(o)).header("Content-Type", "application/json")
            .header("Sewa-Cle", b64(cles.publique)).header("Sewa-Date", date.toString())
            .header("Sewa-Signature", b64(signature ?: lien.signer(methode, chemin, date, o))).build()
        val r = client.send(q, HttpResponse.BodyHandlers.ofByteArray())
        return Reponse(r.statusCode(), r.body().takeIf { it.isNotEmpty() }?.let { json.readTree(it) })
    }

    /** L'échange de clés par SMS, sans le réseau. */
    fun rencontrer(autre: Telephone, reciproque: Boolean = true) {
        repertoire += autre.numero
        if (reciproque) autre.repertoire += numero
        moteur.ouvrir(autre.numero, "?")
        moteur.relier(autre.numero)
        repeat(3) { for ((de, vers) in listOf(this to autre, autre to this)) de.vider { o, t -> vers.moteur.recevoir(de.numero, t, o) } }
        check(s.contact(autre.numero)!!.peutEcrire && autre.s.contact(numero)!!.peutEcrire)
    }

    fun vider(issue: Issue = Issue.ENVOYE, remettre: (ByteArray, Transport) -> Unit = { _, _ -> }): Int {
        var n = 0
        while (true) {
            val sms = moteur.prochainSms() ?: return n
            moteur.resultat(sms, issue)
            n++
            if (issue == Issue.ENVOYE) remettre(sms.octets, sms.transport)
        }
    }

    fun declarer() = envoyer("PUT", "/v1/famille", mapOf(
        "proches" to s.contacts().filter { it.numero in repertoire && it.clePublique != null }.map { mapOf("cle" to it.clePublique, "attestation" to it.attestation) },
    )).ok()!!.also { f -> f.forEach { m -> m["attestation"].takeUnless { it.isNull }?.let { moteur.attestationRecue(octets(m["cle"]), octets(it)) } } }

    fun aider(aide: String, limite: Int = 50, reseau: String = "62401", portee: List<String>? = null, relayes: Int = 0, personnels: Int = 0) = envoyer(
        "PUT", "/v1/cartes",
        listOf(mapOf("id" to sim, "reseau" to reseau, "aide" to aide, "portee" to portee, "limite" to limite, "relayesJour" to relayes, "personnelsJour" to personnels,
            "debutJour" to heure().toEpochMilli() / 86_400_000 * 86_400_000)),
    ).ok()

    fun nouvelles(attendre: Int = 0): JsonNode = envoyer("GET", "/v1/nouvelles?depuis=$depuis&attendre=$attendre").ok()!!

    /** Écrit un message que le réseau refuse, puis le confie à l'entraide. Rend son identifiant et le dernier état. */
    fun confier(vers: Telephone, texte: String, relais: Boolean = true): Triple<Long, Depot, Reponse> {
        val id = moteur.envoyerTexte(vers.numero, texte)!!
        vider(Issue.REFUSE)
        check(moteur.confier(id)) { "message non confié" }
        val d = moteur.depot(moteur.aConfier().single { it.idMessage == id }.id)!!
        return Triple(id, d, deposer(vers, d, relais))
    }

    fun proposer(vers: Telephone, d: Depot) = envoyer("POST", "/v1/relais", mapOf("destinataire" to vers.cles.publique, "nombre" to d.aEnvoyer))

    fun enveloppes(vers: Telephone, d: Depot) = proposer(vers, d).ok()!!["relais"].toList().map {
        mapOf("sim" to it["sim"].asString(), "donnees" to Enveloppe.fermer(octets(it["cle"]), d.id, vers.numero))
    }

    fun deposer(vers: Telephone, d: Depot, relais: Boolean = true): Reponse = envoyer("POST", "/v1/messages", mapOf(
        "id" to d.id, "destinataire" to d.destinataire, "k" to d.k, "aEnvoyer" to d.aEnvoyer, "engagement" to d.engagement, "fragments" to d.fragments,
        "enveloppes" to (if (relais) proposer(vers, d).takeIf { it.statut == 200 }?.let { enveloppes(vers, d) } else null).orEmpty(), "relais" to relais,
    ))

    /** Envoie les SMS confiés à ce téléphone. Rend le numéro où chacun est parti. */
    fun relayer(vers: Telephone, envoyer: Boolean = true): List<String> {
        val taches = nouvelles()["taches"].toList()
        val numeros = taches.map { t ->
            val numero = t["destinataire"]?.takeUnless { it.isNull }?.let { d -> s.contacts().single { octets(d).contentEquals(it.clePublique) }.numero }
                ?: Enveloppe.ouvrir(cles, octets(t["message"]), octets(t["enveloppe"]))!!
            if (envoyer) {
                check(numero == vers.numero)
                vers.moteur.recevoir(this.numero, Transport.UNICODE, octets(t["sms"]))
            }
            numero
        }
        if (taches.isNotEmpty()) envoyer("POST", "/v1/taches", taches.map { mapOf("id" to it["id"].asLong(), "envoye" to envoyer) }).ok()
        return numeros
    }

    fun etat(d: Depot): String? = nouvelles()["suivis"].lastOrNull { octets(it["id"]).contentEquals(d.id) }?.get("etat")?.asString()
    fun recu(d: Depot) = envoyer("POST", "/v1/recus", listOf(d.id)).ok()
    fun dernier(de: Telephone) = s.messages(de.numero).last { it.recu }

    companion object {
        private val client: HttpClient = HttpClient.newHttpClient()
        val json: JsonMapper = jacksonMapperBuilder().build()
        fun b64(o: ByteArray): String = Base64.getEncoder().encodeToString(o)
        fun hex(o: ByteArray): String = HexFormat.of().formatHex(o)
        fun octets(n: JsonNode): ByteArray = Base64.getDecoder().decode(n.asString())
    }
}
