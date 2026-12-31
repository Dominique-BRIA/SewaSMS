package sewachat.serveur

import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import sewachat.protocole.Entraide
import sewachat.protocole.hmac
import java.security.MessageDigest
import java.time.Duration

enum class Motif { INDESIRABLE, MENACE, ESCROQUERIE, AUTRE }

/** [copie] et [cle] sont présentes si la personne accepte de joindre le message. */
class NouveauSignalement(val contact: ByteArray, val message: ByteArray? = null, val motif: Motif, val copie: ByteArray? = null, val cle: ByteArray? = null)

class SanctionVue(val id: Long, val type: String, val raison: String, val fin: Long?, val contestee: Boolean, val reponse: String?)
/** [reponse] : à la contestation d'une sanction levée depuis peu. */
class Etat(val active: Boolean, val sanction: SanctionVue?, val reponse: String?, val limites: Entraide.Limites)
class Contestation(val texte: String)

@Service
class Signalements(private val base: Base, private val reveil: Reveil, private val regles: Regles, private val journal: Journal) {
    private val sql get() = base.jdbc

    fun signaler(moi: Moi, s: NouveauSignalement) = base.ecrire { maintenant ->
        val auteur = moi.membre
        if (s.copie != null && s.copie.size > COPIE_MAX) refuser("TROP_LONG", HttpStatus.BAD_REQUEST)
        val vise = sql.sql("SELECT id_membre FROM membre WHERE cle_publique = :c").param("c", s.contact).query(Long::class.java).optional().orElseGet { refuser("AUCUN_MESSAGE") }
        val depuis = (maintenant - Messages.SIGNALABLE).sql()

        // Seul compte un message passé par le serveur. S'il n'est pas retrouvé, le plus récent de ce contact suffit, sans preuve.
        val recents = sql.sql("SELECT id_message, engagement FROM message_relaye WHERE id_expediteur = :v AND id_destinataire = :a AND date_depot > :d ORDER BY date_depot DESC")
            .param("v", vise).param("a", auteur).param("d", depuis).query { l, _ -> l.getBytes("id_message") to l.getBytes("engagement") }.list()
        val cite = recents.firstOrNull { it.first.contentEquals(s.message) }
        val (id, engagement) = cite ?: recents.firstOrNull() ?: refuser("AUCUN_MESSAGE")
        val preuve = when {
            s.copie == null || s.cle == null -> "ABSENTE"
            cite != null && MessageDigest.isEqual(hmac(s.cle, s.copie), engagement) -> "VERIFIEE"
            else -> "NON_VERIFIEE"
        }

        val deja = sql.sql("SELECT count(*) FROM signalement WHERE id_auteur = :a AND id_vise = :v AND date > :d").param("a", auteur).param("v", vise).param("d", depuis).query(Int::class.java).single()
        if (deja > 0) refuser("DEJA_SIGNALE", HttpStatus.CONFLICT)
        sql.sql("INSERT INTO signalement(id_message, id_auteur, id_vise, motif, copie, preuve, date) VALUES (:id, :a, :v, :motif, :copie, :preuve, :t)")
            .param("id", id).param("a", auteur).param("v", vise).param("motif", s.motif.name).param("copie", s.copie, java.sql.Types.BINARY)
            .param("preuve", preuve).param("t", maintenant.sql()).update()

        // Plusieurs personnes différentes : suspension, le temps qu'un administrateur décide. Un signalement ne sert qu'une fois.
        val auteurs = sql.sql("SELECT count(DISTINCT id_auteur) FROM signalement WHERE id_vise = :v AND date > :d AND id_sanction IS NULL AND date_decision IS NULL")
            .param("v", vise).param("d", (maintenant - Duration.ofDays(regles[Regle.PERIODE].toLong())).sql()).query(Int::class.java).single()
        val dejaSanctionne = sql.sql("SELECT sanctionne(:v, :t)").param("v", vise).param("t", maintenant.sql()).query(Boolean::class.java).single()
        if (auteurs >= regles[Regle.SEUIL] && !dejaSanctionne) {
            val jours = regles[Regle.SUSPENSION]
            val sanction = sql.sql("INSERT INTO sanction(id_membre, type, raison, date_debut, date_fin) VALUES (:v, 'PROVISOIRE', 'Signalé par plusieurs personnes', :t, :f) RETURNING id_sanction")
                .param("v", vise).param("t", maintenant.sql()).param("f", (maintenant + Duration.ofDays(jours.toLong())).sql()).query(Long::class.java).single()
            sql.sql("UPDATE signalement SET id_sanction = :s WHERE id_vise = :v AND date > :d AND id_sanction IS NULL AND date_decision IS NULL")
                .param("s", sanction).param("v", vise).param("d", depuis).update()
            journal.noter(null, "Suspension du membre $vise, $jours jours", "Signalé par $auteurs personnes", maintenant)
            reveil.prevenir(vise)
        }
    }

    /** L'état de la personne. Elle voit la raison d'une sanction, jamais qui l'a signalée. */
    fun etat(moi: Moi): Etat = base.lire { maintenant ->
        val sanction = sql.sql(
            """SELECT s.*, c.id_contestation IS NOT NULL AS contestee, c.reponse FROM sanction s LEFT JOIN contestation c ON c.id_sanction = s.id_sanction
               WHERE s.id_membre = :id AND s.date_debut <= :t AND (s.date_fin IS NULL OR s.date_fin > :t) AND (s.type <> 'AVERTISSEMENT' OR s.date_debut > :d)
               ORDER BY s.type = 'AVERTISSEMENT', s.date_fin DESC NULLS FIRST LIMIT 1""",
        ).param("id", moi.id ?: -1).param("t", maintenant.sql()).param("d", (maintenant - Messages.SIGNALABLE).sql()).query { l, _ ->
            SanctionVue(l.getLong("id_sanction"), l.getString("type"), l.getString("raison"), l.instant("date_fin")?.toEpochMilli(), l.getBoolean("contestee"), l.getString("reponse"))
        }.optional().orElse(null)
        val reponse = sql.sql(
            """SELECT c.reponse FROM contestation c JOIN sanction s ON s.id_sanction = c.id_sanction
               WHERE s.id_membre = :id AND c.date_reponse > :d AND s.date_fin <= :t ORDER BY c.date_reponse DESC LIMIT 1""",
        ).param("id", moi.id ?: -1).param("t", maintenant.sql()).param("d", (maintenant - Duration.ofDays(14)).sql()).query(String::class.java).optional().orElse(null)
        Etat(moi.active, sanction, reponse, regles.limites())
    }

    fun contester(moi: Moi, id: Long, c: Contestation) = base.ecrire { maintenant ->
        val texte = c.texte.trim()
        if (texte.isEmpty() || texte.length > 1000) refuser("TEXTE", HttpStatus.BAD_REQUEST)
        val n = sql.sql("INSERT INTO contestation(id_sanction, texte, date) SELECT id_sanction, :x, :t FROM sanction WHERE id_sanction = :id AND id_membre = :moi ON CONFLICT (id_sanction) DO NOTHING")
            .param("x", texte).param("t", maintenant.sql()).param("id", id).param("moi", moi.id ?: -1).update()
        if (n == 0) refuser("DEJA_CONTESTEE", HttpStatus.CONFLICT)
    }

    companion object {
        private const val COPIE_MAX = 8 * 1024
    }
}
