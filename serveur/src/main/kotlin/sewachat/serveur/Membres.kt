package sewachat.serveur

import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import sewachat.protocole.LienServeur
import sewachat.protocole.hmac
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class Proche(val cle: ByteArray, val attestation: ByteArray? = null)
class Liens(val proches: List<Proche>, val retires: List<ByteArray> = emptyList())

/** [attestation] : à garder par le téléphone, comme s'il l'avait reçue par SMS. */
class MembreFamille(val cle: ByteArray, val reciproque: Boolean, val active: Boolean, val attestation: ByteArray?)

class Carte(
    val id: UUID,
    val reseau: String,
    val aide: Aide,
    val portee: List<String>? = null,
    val limite: Int,
    val relayesJour: Int,
    val personnelsJour: Int,
    /** Minuit, à l'heure du téléphone, en ms. */
    val debutJour: Long,
)

enum class Aide { NON, FAMILLE, TOUS }

class Code(val id: UUID, val numero: String, val texte: String)

/** [code] : à s'envoyer à soi-même par SMS, ou vide si un téléphone de service s'en charge. */
class DemandeCode(val code: String?)

/**
 * Vérifie les numéros. Ils ne restent qu'en mémoire, dix minutes au plus.
 * Sans téléphone de service, le téléphone s'envoie le code à lui-même et constate son arrivée. Le serveur le croit alors sur parole :
 * il refuse seulement de reprendre un numéro dont le téléphone actuel vient de donner signe de vie.
 */
@Service
class Activation(private val base: Base, private val reglages: Reglages, private val horloge: Horloge, private val reveil: Reveil) {
    private class EnCours(val id: UUID, val numero: String, val code: String, val fin: Instant, var essais: Int = 0, var remis: Boolean = false)

    private val hasard = SecureRandom()
    private val demandes = HashMap<String, EnCours>()
    private val historique = HashMap<String, MutableList<Instant>>()
    private val service = reglages.telephonesService.toSet()

    fun demander(moi: Moi, numero: String): DemandeCode {
        if (!reglages.numerosAcceptes.matcher(numero).matches()) refuser("NUMERO", HttpStatus.BAD_REQUEST)
        val code = "%06d".format(hasard.nextInt(1_000_000))
        if (service.isEmpty()) verifierLibre(moi, numero)
        synchronized(this) {
            val maintenant = horloge.maintenant()
            historique.values.removeAll { l -> l.removeAll { it < maintenant - JOUR }; l.isEmpty() }
            demandes.values.removeAll { it.fin < maintenant }
            if (compte(nom(moi)) >= PAR_PERSONNE || compte(empreinte(numero)) >= PAR_PERSONNE || compte("tous") >= reglages.codesParJour)
                refuser("TROP_DE_CODES", HttpStatus.TOO_MANY_REQUESTS)
            for (n in listOf(nom(moi), empreinte(numero), "tous")) historique.getOrPut(n) { ArrayList() } += maintenant
            demandes[nom(moi)] = EnCours(UUID.randomUUID(), numero, code, maintenant + VALIDITE)
        }
        if (service.isEmpty()) return DemandeCode(code)
        base.lire {
            base.jdbc.sql("SELECT id_membre FROM membre WHERE cle_publique IN (:cles)").param("cles", service.map { Base64.getDecoder().decode(it) })
                .query(Long::class.java).tous()
        }.forEach { reveil.prevenir(it) }
        return DemandeCode(null)
    }

    private fun verifierLibre(moi: Moi, numero: String) = base.lire { maintenant ->
        val pris = base.jdbc.sql("SELECT count(*) FROM membre WHERE empreinte_numero = :e AND cle_publique <> :c AND derniere_vue > :t")
            .param("e", hmac(reglages.secretNumeros, numero.toByteArray())).param("c", moi.cle).param("t", (maintenant - VIVANT).sql()).query(Int::class.java).single()
        if (pris > 0) refuser("NUMERO_UTILISE", HttpStatus.CONFLICT)
    }

    /** Les codes à envoyer par SMS, pour un téléphone de service seulement. */
    fun aEnvoyer(moi: Moi): List<Code> {
        if (nom(moi) !in service) return emptyList()
        return synchronized(this) {
            demandes.values.filter { !it.remis && it.fin > horloge.maintenant() }.onEach { it.remis = true }
                .map { Code(it.id, it.numero, "SewaSMS : votre code est ${it.code}. Ne le donnez à personne.") }
        }
    }

    fun confirmer(moi: Moi, code: String) {
        val numero = synchronized(this) {
            val d = demandes[nom(moi)]?.takeIf { it.fin > horloge.maintenant() } ?: refuser("CODE_EXPIRE")
            if (++d.essais > ESSAIS) {
                demandes.remove(nom(moi))
                refuser("CODE_EXPIRE")
            }
            if (d.code != code) refuser("CODE_FAUX")
            demandes.remove(nom(moi))
            d.numero
        }
        if (service.isEmpty()) verifierLibre(moi, numero)
        base.ecrire { rattacher(moi.cle, hmac(reglages.secretNumeros, numero.toByteArray())) }
    }

    /** Une personne qui réinstalle l'application retrouve le même membre, donc ses sanctions, avec sa nouvelle clé. */
    private fun rattacher(cle: ByteArray, empreinte: ByteArray) {
        val sql = base.jdbc
        fun chercher(colonne: String, v: ByteArray) =
            sql.sql("SELECT id_membre FROM membre WHERE $colonne = :v").param("v", v).query(Long::class.java).optional().orElse(null)
        val parNumero = chercher("empreinte_numero", empreinte)
        val parCle = chercher("cle_publique", cle)
        when {
            parNumero == null && parCle == null ->
                sql.sql("INSERT INTO membre(cle_publique, empreinte_numero) VALUES (:c, :e)").param("c", cle).param("e", empreinte).update()
            parNumero == null ->
                sql.sql("UPDATE membre SET empreinte_numero = :e WHERE id_membre = :id").param("e", empreinte).param("id", parCle).update()
            parNumero != parCle -> {
                // Les attestations nommaient l'ancienne clé : elles ne valent plus rien.
                sql.sql("DELETE FROM lien WHERE id_membre = :n OR id_proche = :n").param("n", parNumero).update()
                if (parCle != null) {
                    for (r in listOf(
                        "UPDATE lien SET id_membre = :n WHERE id_membre = :c", "UPDATE lien SET id_proche = :n WHERE id_proche = :c",
                        "UPDATE message_relaye SET id_expediteur = :n WHERE id_expediteur = :c", "UPDATE message_relaye SET id_destinataire = :n WHERE id_destinataire = :c",
                        "UPDATE carte_sim SET id_membre = :n WHERE id_membre = :c",
                    )) sql.sql(r).param("n", parNumero).param("c", parCle).update()
                    // Une sanction reste attachée à son numéro.
                    sql.sql("DELETE FROM membre WHERE id_membre = :c AND empreinte_numero IS NULL").param("c", parCle).update()
                    sql.sql("UPDATE membre SET cle_publique = NULL WHERE id_membre = :c").param("c", parCle).update()
                }
                sql.sql("UPDATE membre SET cle_publique = :cle, jeton_reveil = NULL WHERE id_membre = :n").param("cle", cle).param("n", parNumero).update()
            }
        }
    }

    private fun compte(nom: String) = historique[nom]?.size ?: 0
    private fun nom(moi: Moi): String = Base64.getEncoder().encodeToString(moi.cle)
    private fun empreinte(numero: String): String = Base64.getEncoder().encodeToString(hmac(reglages.secretNumeros, numero.toByteArray()))

    companion object {
        private val JOUR = Duration.ofDays(1)
        private val VALIDITE = Duration.ofMinutes(10)
        private val VIVANT = Duration.ofMinutes(10)
        private const val PAR_PERSONNE = 3
        private const val ESSAIS = 5
    }
}

@Service
class Famille(private val base: Base, private val reglages: Reglages) {

    fun declarer(moi: Moi, l: Liens): List<MembreFamille> {
        val id = moi.membre
        if (l.proches.size + l.retires.size > PROCHES_MAX) refuser("TROP_DE_PROCHES", HttpStatus.BAD_REQUEST)
        base.ecrire { maintenant ->
            for (p in l.proches) {
                val autre = membre(p.cle)?.takeIf { it != id } ?: continue
                lier(id, autre, maintenant, null)
                val date = p.attestation?.let { LienServeur.duServeur(reglages.cles, p.cle)?.verifierAttestation(moi.cle, it) } ?: continue
                if (date <= maintenant.toEpochMilli() + 24 * 3_600_000L) lier(autre, id, Instant.ofEpochMilli(date), p.attestation)
            }
            for (c in l.retires) membre(c)?.takeIf { it != id }?.let { autre ->
                base.jdbc.sql("INSERT INTO lien VALUES (:a, :b, :t, NULL, true) ON CONFLICT (id_membre, id_proche) DO UPDATE SET retire = true, preuve = NULL, date_declaration = :t")
                    .param("a", id).param("b", autre).param("t", maintenant.sql()).update()
            }
        }
        return lire(moi)
    }

    /** Une déclaration plus ancienne qu'un retrait ne compte pas : une vieille attestation ne fait pas revenir un proche retiré. */
    private fun lier(de: Long, vers: Long, date: Instant, preuve: ByteArray?) {
        base.jdbc.sql(
            """INSERT INTO lien VALUES (:a, :b, :t, :p, false) ON CONFLICT (id_membre, id_proche)
               DO UPDATE SET date_declaration = :t, preuve = :p, retire = false WHERE lien.date_declaration < :t""",
        ).param("a", de).param("b", vers).param("t", date.sql()).param("p", preuve, java.sql.Types.BINARY).update()
    }

    private fun membre(cle: ByteArray): Long? {
        if (LienServeur.duServeur(reglages.cles, cle.takeIf { it.size == 32 } ?: return null) == null) return null
        base.jdbc.sql("INSERT INTO membre(cle_publique) VALUES (:c) ON CONFLICT (cle_publique) DO NOTHING").param("c", cle).update()
        return base.jdbc.sql("SELECT id_membre FROM membre WHERE cle_publique = :c").param("c", cle).query(Long::class.java).single()
    }

    fun lire(moi: Moi): List<MembreFamille> = base.lire { maintenant ->
        base.jdbc.sql(
            """SELECT m.cle_publique, m.empreinte_numero IS NOT NULL AS active, proches(:moi, m.id_membre) AS reciproque
               FROM lien l JOIN membre m ON m.id_membre = l.id_proche
               WHERE l.id_membre = :moi AND NOT l.retire AND m.cle_publique IS NOT NULL ORDER BY m.id_membre""",
        ).param("moi", moi.id ?: return@lire emptyList()).query { l, _ ->
            val cle = l.getBytes("cle_publique")
            val reciproque = l.getBoolean("reciproque")
            MembreFamille(cle, reciproque, l.getBoolean("active"), if (reciproque) LienServeur.duServeur(reglages.cles, cle)?.attester(moi.cle, maintenant.toEpochMilli()) else null)
        }.list()
    }

    fun cartes(moi: Moi, cartes: List<Carte>) {
        val id = moi.membre
        if (cartes.size > 4 || cartes.any { !it.valable }) refuser("CARTE", HttpStatus.BAD_REQUEST)
        base.ecrire {
            // Une carte retirée garde ses compteurs : elle peut revenir dans la journée.
            base.jdbc.sql("UPDATE carte_sim SET aide = 'NON' WHERE id_membre = :id").param("id", id).update()
            for (c in cartes) {
                val n = base.jdbc.sql(
                    """INSERT INTO carte_sim VALUES (:sim, :id, :reseau, :aide, CAST(:portee AS varchar[]), :limite, :relayes, :personnels, :debut)
                       ON CONFLICT (id_sim) DO UPDATE SET reseau = excluded.reseau, aide = excluded.aide, portee = excluded.portee, limite_jour = excluded.limite_jour,
                       relayes_jour = excluded.relayes_jour, personnels_jour = excluded.personnels_jour, debut_jour = excluded.debut_jour
                       WHERE carte_sim.id_membre = excluded.id_membre""",
                ).param("sim", c.id).param("id", id).param("reseau", c.reseau).param("aide", c.aide.name)
                    .param("portee", c.portee?.joinToString(",", "{", "}"), java.sql.Types.VARCHAR).param("limite", c.limite)
                    .param("relayes", c.relayesJour).param("personnels", c.personnelsJour).param("debut", Instant.ofEpochMilli(c.debutJour).sql()).update()
                if (n == 0) refuser("CARTE", HttpStatus.CONFLICT)
            }
        }
    }

    fun reveil(moi: Moi, jeton: String?) {
        if (jeton != null && jeton.length !in 1..4096) refuser("JETON", HttpStatus.BAD_REQUEST)
        val id = moi.membre
        base.ecrire {
            base.jdbc.sql("UPDATE membre SET jeton_reveil = NULL WHERE jeton_reveil = :j").param("j", jeton, java.sql.Types.VARCHAR).update()
            base.jdbc.sql("UPDATE membre SET jeton_reveil = :j, dernier_reveil = NULL WHERE id_membre = :id").param("j", jeton, java.sql.Types.VARCHAR).param("id", id).update()
        }
    }

    private val Carte.valable get() = RESEAU.matches(reseau) && portee.orEmpty().all { RESEAU.matches(it) } &&
        limite in 0..sewachat.protocole.Entraide.LIMITE_MAX && relayesJour >= 0 && personnelsJour >= 0

    companion object {
        private const val PROCHES_MAX = 300
        private val RESEAU = Regex("\\d{5,6}")
    }
}
