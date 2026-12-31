package sewachat.serveur

import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import sewachat.protocole.Entraide
import sewachat.protocole.Entraide.Candidat
import sewachat.protocole.Entraide.Compteurs
import sewachat.protocole.Marquage
import sewachat.protocole.TAILLE_ENTETE
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Une carte SIM pour laquelle l'expéditeur doit chiffrer le numéro du destinataire. */
class RelaisPropose(val sim: UUID, val cle: ByteArray)
class Propositions(val possible: Boolean, val relais: List<RelaisPropose>)
class EnveloppeRecue(val sim: UUID, val donnees: ByteArray)

class NouveauMessage(
    val id: ByteArray,
    val destinataire: ByteArray,
    val k: Int,
    val aEnvoyer: Int,
    val engagement: ByteArray,
    val fragments: List<ByteArray>,
    val enveloppes: List<EnveloppeRecue> = emptyList(),
    /** Faux : Internet seulement. En cas d'échec, l'expéditeur envoie lui-même le SMS. */
    val relais: Boolean,
)

class Suivi(val id: ByteArray, val etat: String)
class MessageRecu(val id: ByteArray, val fragments: List<ByteArray>)

/** Un SMS à envoyer. [destinataire] est la clé d'un proche commun ; sinon [enveloppe] contient le numéro. */
class Tache(
    val id: Long,
    val message: ByteArray,
    val sim: UUID,
    val sms: ByteArray,
    val destinataire: ByteArray?,
    val enveloppe: ByteArray?,
    val limite: Long,
)

class Resultat(val id: Long, val envoye: Boolean)

/** [heure] : à renvoyer dans « depuis » à la demande suivante. */
class Nouvelles(val heure: Long, val suivis: List<Suivi>, val boite: List<MessageRecu>, val taches: List<Tache>, val codes: List<Code>) {
    val vide get() = suivis.isEmpty() && boite.isEmpty() && taches.isEmpty() && codes.isEmpty()
}

@Service
class Messages(private val base: Base, private val reveil: Reveil, private val activation: Activation, private val regles: Regles) {
    private val sql get() = base.jdbc

    private class Ligne(val id: ByteArray, val expediteur: Long, val destinataire: Long, val etat: String, val aEnvoyer: Int, val relais: Boolean, val date: Instant)

    private class CarteLibre(val sim: UUID, val cle: ByteArray, val distance: Int, val meme: Boolean, val compteurs: Compteurs, val limites: Entraide.Limites) {
        fun candidat(toutDeSuite: Boolean) = Candidat(this, distance, meme, Entraide.capacite(compteurs, toutDeSuite, limites))
    }

    // ------------------------------------------------------------------ Dépôt

    /** Les relais à qui le numéro du destinataire devra être chiffré, dans l'ordre où ils seraient sollicités. */
    fun proposer(moi: Moi, destinataire: ByteArray, nombre: Int): Propositions = base.lire { maintenant ->
        val (a, b) = correspondants(moi, destinataire, maintenant)
        val cartes = cartes(a, b, maintenant)
        val reste = resteInconnus(a, maintenant)
        val possible = Entraide.repartirParEtapes(nombre, cartes.map { it.candidat(true) }, cartes.map { it.candidat(false) }, reste) != null
        // Des enveloppes de réserve servent aux reprises, même si l'expéditeur s'est déconnecté.
        val utiles = cartes.filter { it.distance != Entraide.PROCHE_COMMUN && it.candidat(false).capacite > 0 }
            .sortedWith(compareBy({ it.candidat(true).rang }, { -it.candidat(true).capacite })).take(PROPOSITIONS)
        Propositions(possible, utiles.map { RelaisPropose(it.sim, it.cle) })
    }

    fun deposer(moi: Moi, m: NouveauMessage): Suivi {
        val tailles = m.fragments.map { it.size }.toSet()
        val permises = listOf(Marquage.UTILE, Marquage.UTILE_REDUIT).map { TAILLE_ENTETE + Marquage.TAILLE + it }
        val valable = m.id.size == 16 && m.engagement.size == 32 && m.k in 1..64 && m.aEnvoyer == m.k + Entraide.parite(m.k) &&
            m.fragments.size == m.aEnvoyer + m.k && tailles.size == 1 && tailles.single() in permises &&
            m.enveloppes.size <= PROPOSITIONS && m.enveloppes.all { it.donnees.size == 64 }
        if (!valable) refuser("MESSAGE", HttpStatus.BAD_REQUEST)
        return base.ecrire { maintenant ->
            val (a, b) = correspondants(moi, m.destinataire, maintenant)
            // La réponse précédente a pu se perdre : le même dépôt rend le même état.
            ligne(m.id)?.let { return@ecrire if (it.expediteur == a && it.destinataire == b) Suivi(it.id, it.etat) else refuser("MESSAGE", HttpStatus.CONFLICT) }
            val enCours = sql.sql("SELECT count(*) FROM message_relaye WHERE id_expediteur = :a AND etat IN ('DEPOSE', 'ATTENTE', 'CONFIE')")
                .param("a", a).query(Int::class.java).single()
            if (enCours >= EN_COURS_MAX) refuser("TROP_DE_MESSAGES", HttpStatus.TOO_MANY_REQUESTS)
            val connecte = connecte(b, maintenant)
            if (!connecte && !m.relais) return@ecrire Suivi(m.id, "EXPIRE")
            sql.sql(
                """INSERT INTO message_relaye(id_message, id_expediteur, id_destinataire, etat, k, a_envoyer, relais, engagement, date_depot, date_etat)
                   VALUES (:id, :a, :b, 'DEPOSE', :k, :n, :relais, :e, :t, :t)""",
            ).param("id", m.id).param("a", a).param("b", b).param("k", m.k).param("n", m.aEnvoyer).param("relais", m.relais)
                .param("e", m.engagement).param("t", maintenant.sql()).update()
            m.fragments.forEachIndexed { i, f ->
                sql.sql("INSERT INTO fragment VALUES (:id, :rang, :d)").param("id", m.id).param("rang", i).param("d", f).update()
            }
            ajouterEnveloppes(m.id, m.enveloppes)
            if (connecte) reveil.reveiller(maintenant, b) else repartir(m.id, maintenant)
            Suivi(m.id, ligne(m.id)!!.etat)
        }
    }

    /** L'expéditeur, revenu en ligne, ouvre le message à d'autres relais. */
    fun completer(moi: Moi, id: ByteArray, enveloppes: List<EnveloppeRecue>, nombre: Int): Suivi = base.ecrire { maintenant ->
        val m = ligne(id)?.takeIf { it.expediteur == moi.membre } ?: refuser("INCONNU", HttpStatus.NOT_FOUND)
        verifierSanction(m.expediteur, maintenant)
        if (enveloppes.size > PROPOSITIONS || enveloppes.any { it.donnees.size != 64 } || nombre !in 0..64) refuser("MESSAGE", HttpStatus.BAD_REQUEST)
        if (m.etat in listOf("RECU", "EXPIRE", "ANNULE")) return@ecrire Suivi(id, m.etat)
        ajouterEnveloppes(id, enveloppes)
        if (nombre > 0) {
            // Le destinataire a perdu des SMS : la réserve sert, mais pas au-delà.
            val n = sql.sql("UPDATE message_relaye SET a_envoyer = LEAST(a_envoyer + :n, (SELECT count(*) FROM fragment f WHERE f.id_message = :id)) WHERE id_message = :id AND a_envoyer < (SELECT count(*) FROM fragment f WHERE f.id_message = :id)")
                .param("n", nombre).param("id", id).update()
            if (n == 0) refuser("RESERVE_EPUISEE")
        }
        if (m.relais) repartir(id, maintenant)
        Suivi(id, ligne(id)!!.etat)
    }

    fun annuler(moi: Moi, id: ByteArray) = base.ecrire { maintenant ->
        val m = ligne(id)?.takeIf { it.expediteur == moi.id } ?: return@ecrire
        if (m.etat in listOf("DEPOSE", "ATTENTE", "CONFIE", "ENVOYE")) terminer(m, "ANNULE", maintenant)
    }

    private fun ajouterEnveloppes(id: ByteArray, enveloppes: List<EnveloppeRecue>) {
        for (e in enveloppes)
            sql.sql("INSERT INTO enveloppe SELECT :id, id_sim, :d FROM carte_sim WHERE id_sim = :sim ON CONFLICT (id_message, id_sim) DO UPDATE SET numero_chiffre = excluded.numero_chiffre")
                .param("id", id).param("sim", e.sim).param("d", e.donnees).update()
    }

    /** L'entraide ne sert qu'entre proches, et pas à une personne sanctionnée. */
    private fun correspondants(moi: Moi, destinataire: ByteArray, maintenant: Instant): Pair<Long, Long> {
        val a = moi.membre
        verifierSanction(a, maintenant)
        val b = sql.sql("SELECT id_membre FROM membre WHERE cle_publique = :c AND proches(:a, id_membre)").param("c", destinataire).param("a", a)
            .query(Long::class.java).optional().orElseGet { refuser("PAS_PROCHE") }
        return a to b
    }

    private fun verifierSanction(id: Long, maintenant: Instant) {
        if (sql.sql("SELECT sanctionne(:a, :t)").param("a", id).param("t", maintenant.sql()).query(Boolean::class.java).single()) refuser("SANCTIONNE")
    }

    private fun connecte(id: Long, maintenant: Instant) = reveil.connecte(id) ||
        sql.sql("SELECT coalesce(m.derniere_vue > :vu, false) OR :reveil AND reveillable(m, :t) FROM membre m WHERE id_membre = :id")
            .param("vu", (maintenant - CONNECTE).sql()).param("reveil", reveil.possible).param("t", maintenant.sql()).param("id", id).query(Boolean::class.java).single()

    private fun ligne(id: ByteArray): Ligne? = sql.sql("SELECT * FROM message_relaye WHERE id_message = :id").param("id", id).query { l, _ ->
        Ligne(id, l.getLong("id_expediteur"), l.getLong("id_destinataire"), l.getString("etat"), l.getInt("a_envoyer"), l.getBoolean("relais"), l.instant("date_depot")!!)
    }.optional().orElse(null)

    private fun changer(m: Ligne, etat: String, maintenant: Instant) {
        if (sql.sql("UPDATE message_relaye SET etat = :e, date_etat = :t WHERE id_message = :id AND etat <> :e").param("e", etat).param("t", maintenant.sql()).param("id", m.id).update() > 0)
            reveil.prevenir(m.expediteur)
    }

    /** Le contenu est effacé dès qu'il ne sert plus. */
    private fun terminer(m: Ligne, etat: String, maintenant: Instant) {
        changer(m, etat, maintenant)
        sql.sql("UPDATE attribution SET etat = 'ANNULEE' WHERE id_message = :id AND etat = 'CONFIEE'").param("id", m.id).update()
        for (t in listOf("fragment", "enveloppe")) sql.sql("DELETE FROM $t WHERE id_message = :id").param("id", m.id).update()
    }

    // ------------------------------------------------------------------ Répartition

    /** Les cartes qui peuvent aider A à écrire à B, avec ce qu'elles ont déjà envoyé. */
    private fun cartes(a: Long, b: Long, maintenant: Instant, message: ByteArray? = null): List<CarteLibre> {
        // L'opérateur de B n'est sûr que si toutes ses cartes sont chez le même.
        fun reseaux(id: Long) = sql.sql("SELECT DISTINCT reseau FROM carte_sim WHERE id_membre = :id").param("id", id).query(String::class.java).tous()
        val reseauB = reseaux(b)
        val operateur = reseauB.singleOrNull()
        val limites = regles.limites()
        val pays = (reseauB + reseaux(a)).firstOrNull()?.take(3)
        return sql.sql(
            """WITH carte AS (
                 SELECT s.*, m.cle_publique, proches(m.id_membre, :a) AS proche_a, proches(m.id_membre, :b) AS proche_b,
                   s.debut_jour + greatest(0, floor(extract(epoch FROM (:t - s.debut_jour)) / 86400)) * interval '1 day' AS jour
                 FROM carte_sim s JOIN membre m ON m.id_membre = s.id_membre
                 WHERE s.aide <> 'NON' AND m.id_membre NOT IN (:a, :b) AND m.cle_publique IS NOT NULL AND m.empreinte_numero IS NOT NULL
                   AND (m.derniere_vue > :vu OR :reveil AND reveillable(m, :t)) AND NOT sanctionne(m.id_membre, :t)
                   AND (s.portee IS NULL OR CAST(:operateur AS varchar) = ANY (s.portee))
                   AND (CAST(:pays AS varchar) IS NULL OR left(s.reseau, 3) = CAST(:pays AS varchar))
                   AND (CAST(:message AS bytea) IS NULL
                     OR NOT EXISTS (SELECT 1 FROM attribution x WHERE x.id_message = :message AND x.id_sim = s.id_sim AND x.etat IN ('EXPIREE', 'REFUSEE') AND x.date_confiee > :muet))
               )
               SELECT c.*, u.* FROM carte c CROSS JOIN LATERAL (
                 SELECT count(*) FILTER (WHERE x.date_confiee >= c.jour) AS confies_jour,
                   count(*) FILTER (WHERE x.date_confiee > :heure) AS confies_heure,
                   count(DISTINCT r.id_destinataire) FILTER (WHERE x.date_confiee >= c.jour) AS destinataires,
                   coalesce(bool_or(r.id_destinataire = :b AND x.date_confiee >= c.jour), false) AS deja
                 FROM attribution x JOIN message_relaye r ON r.id_message = x.id_message
                 WHERE x.id_sim = c.id_sim AND x.etat IN ('CONFIEE', 'ENVOYEE') AND x.date_confiee > :veille
               ) u WHERE c.proche_a OR c.aide = 'TOUS'""",
        ).param("a", a).param("b", b).param("t", maintenant.sql()).param("vu", (maintenant - JOIGNABLE).sql()).param("reveil", reveil.possible).param("heure", (maintenant - HEURE).sql())
            .param("veille", (maintenant - JOUR).sql()).param("muet", (maintenant - MUET).sql())
            .param("operateur", operateur, java.sql.Types.VARCHAR).param("pays", pays, java.sql.Types.VARCHAR).param("message", message, java.sql.Types.BINARY)
            .query { l, _ ->
                val duJour = l.instant("jour") == l.instant("debut_jour")
                CarteLibre(
                    l.getObject("id_sim", UUID::class.java), l.getBytes("cle_publique"),
                    if (!l.getBoolean("proche_a")) Entraide.INCONNU else if (l.getBoolean("proche_b")) Entraide.PROCHE_COMMUN else Entraide.PROCHE_EXPEDITEUR,
                    l.getString("reseau") == operateur,
                    Compteurs(
                        limite = l.getInt("limite_jour"), relayesJour = maxOf(l.getInt("confies_jour"), if (duJour) l.getInt("relayes_jour") else 0),
                        relayesHeure = l.getInt("confies_heure"), personnelsJour = if (duJour) l.getInt("personnels_jour") else 0,
                        destinatairesJour = l.getInt("destinataires"), dejaAide = l.getBoolean("deja"),
                    ),
                    limites,
                )
            }.list()
    }

    private fun resteInconnus(a: Long, maintenant: Instant) = regles[Regle.INCONNUS_PAR_JOUR] - sql.sql(
        """SELECT count(*) FROM attribution x JOIN message_relaye r ON r.id_message = x.id_message
           WHERE r.id_expediteur = :a AND x.distance = ${Entraide.INCONNU} AND x.etat IN ('CONFIEE', 'ENVOYEE') AND x.date_confiee > :veille""",
    ).param("a", a).param("veille", (maintenant - JOUR).sql()).query(Int::class.java).single()

    /** Confie les SMS qui manquent. Un relais muet ou qui a refusé est remplacé par un autre, avec un fragment nouveau. */
    private fun repartir(id: ByteArray, maintenant: Instant) {
        val m = ligne(id) ?: return
        val attributions = sql.sql("SELECT rang, etat FROM attribution WHERE id_message = :id").param("id", id).query { l, _ -> l.getInt("rang") to l.getString("etat") }.list()
        val pris = attributions.filter { it.second == "CONFIEE" || it.second == "ENVOYEE" }.map { it.first }.toSet()
        val manque = m.aEnvoyer - pris.size
        if (manque <= 0) return
        val enveloppes = sql.sql("SELECT id_sim FROM enveloppe WHERE id_message = :id").param("id", id).query(UUID::class.java).tous().toSet()
        val cartes = cartes(m.expediteur, m.destinataire, maintenant, id).filter { it.distance == Entraide.PROCHE_COMMUN || it.sim in enveloppes }
        val parts = Entraide.repartirParEtapes(manque, cartes.map { it.candidat(true) }, cartes.map { it.candidat(false) }, resteInconnus(m.expediteur, maintenant)).orEmpty()
        if (parts.isEmpty()) {
            if (m.etat != "CONFIE") changer(m, "ATTENTE", maintenant)
            return
        }
        val total = sql.sql("SELECT count(*) FROM fragment WHERE id_message = :id").param("id", id).query(Int::class.java).single()
        val essayes = attributions.map { it.first }.toSet()
        val rangs = ((0 until total).filter { it !in essayes } + (0 until total).filter { it in essayes && it !in pris }).iterator()
        for ((carte, n) in parts) {
            val limite = maintenant + Duration.ofMillis(Entraide.delai(n))
            repeat(n) {
                sql.sql("INSERT INTO attribution(id_message, rang, id_sim, distance, date_confiee, date_limite) VALUES (:id, :rang, :sim, :d, :t, :l)")
                    .param("id", id).param("rang", rangs.next()).param("sim", carte.sim).param("d", carte.distance)
                    .param("t", maintenant.sql()).param("l", limite.sql()).update()
            }
        }
        val relais = sql.sql("SELECT DISTINCT id_membre FROM carte_sim WHERE id_sim IN (:sims)").param("sims", parts.map { it.first.sim }).query(Long::class.java).tous()
        reveil.reveiller(maintenant, *relais.toLongArray())
        changer(m, "CONFIE", maintenant)
    }

    // ------------------------------------------------------------------ Résultats

    /** Ce que les relais ont envoyé ou refusé. Une réponse tardive compte encore : le SMS est bien parti. */
    fun resultats(moi: Moi, resultats: List<Resultat>) = base.ecrire { maintenant ->
        val touches = LinkedHashMap<String, ByteArray>()
        for (r in resultats.take(200)) {
            val id = sql.sql(
                """UPDATE attribution x SET etat = :e FROM carte_sim s
                   WHERE x.id_attribution = :id AND s.id_sim = x.id_sim AND s.id_membre = :moi AND x.etat IN ('CONFIEE', 'EXPIREE', 'ANNULEE') RETURNING x.id_message""",
            ).param("e", if (r.envoye) "ENVOYEE" else "REFUSEE").param("id", r.id).param("moi", moi.membre).query(ByteArray::class.java).optional().orElse(null) ?: continue
            touches[id.contentToString()] = id
        }
        for (id in touches.values) {
            val m = ligne(id) ?: continue
            if (m.etat != "CONFIE" && m.etat != "ATTENTE") continue
            val envoyes = sql.sql("SELECT count(DISTINCT rang) FROM attribution WHERE id_message = :id AND etat = 'ENVOYEE'").param("id", id).query(Int::class.java).single()
            if (envoyes >= m.aEnvoyer) changer(m, "ENVOYE", maintenant) else repartir(id, maintenant)
        }
    }

    /** Le destinataire a tout reçu, ou l'expéditeur a reçu son accusé par SMS. */
    fun recus(moi: Moi, ids: List<ByteArray>) = base.ecrire { maintenant ->
        for (id in ids.take(200)) {
            val m = ligne(id)?.takeIf { it.destinataire == moi.id || it.expediteur == moi.id } ?: continue
            if (m.etat in listOf("DEPOSE", "ATTENTE", "CONFIE", "ENVOYE")) terminer(m, "RECU", maintenant)
        }
    }

    // ------------------------------------------------------------------ Nouvelles

    /** Ce qui a changé depuis [depuis]. La demande reste ouverte jusqu'à [attendre] secondes s'il n'y a rien. */
    fun nouvelles(moi: Moi, depuis: Long, attendre: Int): Nouvelles {
        val id = moi.id ?: return Nouvelles(depuis, emptyList(), emptyList(), emptyList(), emptyList())
        return reveil.attendre(id, Duration.ofSeconds(attendre.coerceIn(0, 50).toLong()), { lireNouvelles(moi, id, Instant.ofEpochMilli(maxOf(0, depuis))) }) { !it.vide }
    }

    private fun lireNouvelles(moi: Moi, id: Long, depuis: Instant): Nouvelles = base.lire { maintenant ->
        val suivis = sql.sql("SELECT id_message, etat FROM message_relaye WHERE id_expediteur = :id AND date_etat >= :d ORDER BY date_etat").param("id", id).param("d", depuis.sql())
            .query { l, _ -> Suivi(l.getBytes("id_message"), l.getString("etat")) }.list().filter { it.etat != "DEPOSE" && it.etat != "ANNULE" }
        val boite = sql.sql(
            """SELECT id_message FROM message_relaye WHERE id_destinataire = :id AND etat IN ('DEPOSE', 'ATTENTE', 'CONFIE', 'ENVOYE')
               AND date_depot >= :d ORDER BY date_depot LIMIT 20""",
        ).param("id", id).param("d", depuis.sql()).query(ByteArray::class.java).tous().map { m ->
            MessageRecu(m, sql.sql("SELECT f.donnees FROM fragment f JOIN message_relaye r ON r.id_message = f.id_message WHERE f.id_message = :id AND f.rang < r.k ORDER BY f.rang").param("id", m).query(ByteArray::class.java).tous())
        }
        val taches = sql.sql(
            """SELECT x.*, f.donnees, d.cle_publique, e.numero_chiffre FROM attribution x JOIN carte_sim s ON s.id_sim = x.id_sim
               JOIN message_relaye r ON r.id_message = x.id_message JOIN membre d ON d.id_membre = r.id_destinataire
               JOIN fragment f ON f.id_message = x.id_message AND f.rang = x.rang
               LEFT JOIN enveloppe e ON e.id_message = x.id_message AND e.id_sim = x.id_sim
               WHERE s.id_membre = :id AND x.etat = 'CONFIEE' AND x.date_confiee >= :d AND x.date_limite > :t ORDER BY x.id_attribution""",
        ).param("id", id).param("d", depuis.sql()).param("t", maintenant.sql()).query { l, _ ->
            val commun = l.getInt("distance") == Entraide.PROCHE_COMMUN
            Tache(
                l.getLong("id_attribution"), l.getBytes("id_message"), l.getObject("id_sim", UUID::class.java), l.getBytes("donnees"),
                if (commun) l.getBytes("cle_publique") else null, if (commun) null else l.getBytes("numero_chiffre"), l.instant("date_limite")!!.toEpochMilli(),
            )
        }.list()
        Nouvelles(maintenant.toEpochMilli(), suivis, boite, taches, activation.aEnvoyer(moi))
    }

    // ------------------------------------------------------------------ Échéances

    @Scheduled(fixedDelayString = "\${sewasms.echeances:5000}")
    fun echeances() = base.ecrire { maintenant ->
        val t = maintenant.sql()
        val touches = sql.sql("UPDATE attribution SET etat = 'EXPIREE' WHERE etat = 'CONFIEE' AND date_limite <= :t RETURNING id_message").param("t", t).query(ByteArray::class.java).tous()
        // Un message trop vieux, puis ceux que personne n'a pris par Internet, puis ceux à qui il manque des SMS.
        for (id in ids("etat IN ('DEPOSE', 'ATTENTE', 'CONFIE', 'ENVOYE') AND date_depot <= :d", maintenant - CONSERVATION)) terminer(ligne(id)!!, "EXPIRE", maintenant)
        for (id in ids("etat = 'DEPOSE' AND date_depot <= :d", maintenant - REPONSE_INTERNET)) {
            val m = ligne(id)!!
            if (m.relais) repartir(id, maintenant) else terminer(m, "EXPIRE", maintenant)
        }
        val incomplets = ids(
            """etat IN ('ATTENTE', 'CONFIE') AND date_depot <= :d AND a_envoyer > (SELECT count(*) FROM attribution x
               WHERE x.id_message = message_relaye.id_message AND x.etat IN ('CONFIEE', 'ENVOYEE'))""", maintenant,
        )
        for (id in incomplets) repartir(id, maintenant)
        touches.size
    }

    @Scheduled(fixedDelayString = "\${sewasms.menage:3600000}")
    fun menage() = base.ecrire { maintenant ->
        sql.sql("DELETE FROM message_relaye WHERE date_depot <= :d").param("d", (maintenant - SIGNALABLE).sql()).update()
        sql.sql("UPDATE signalement SET copie = NULL WHERE date_decision <= :d").param("d", (maintenant - Duration.ofDays(90)).sql()).update()
    }

    private fun ids(condition: String, date: Instant): List<ByteArray> =
        sql.sql("SELECT id_message FROM message_relaye WHERE $condition ORDER BY date_depot").param("d", date.sql()).query(ByteArray::class.java).tous()

    companion object {
        const val PROPOSITIONS = 12
        private const val EN_COURS_MAX = 20
        private val HEURE = Duration.ofHours(1)
        private val JOUR = Duration.ofDays(1)
        private val CONNECTE = Duration.ofSeconds(60)

        /** Un relais dont on n'a pas de nouvelles depuis plus longtemps n'est pas sollicité, sauf s'il peut être réveillé. */
        private val JOIGNABLE = Duration.ofMinutes(15)

        /** Un relais qui n'a pas répondu, ou qui a refusé, n'est pas redemandé tout de suite pour le même message. */
        private val MUET = Duration.ofMinutes(30)
        val REPONSE_INTERNET: Duration = Duration.ofSeconds(30)
        val CONSERVATION: Duration = Duration.ofHours(48)
        val SIGNALABLE: Duration = Duration.ofDays(30)
    }
}
