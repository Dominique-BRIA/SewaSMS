package sewachat.serveur

import org.springframework.stereotype.Component
import sewachat.protocole.Entraide
import java.time.Instant

/** Les limites que l'administrateur peut changer. [max] : au-delà, les téléphones refuseraient. */
enum class Regle(val libelle: String, val detail: String, val unite: String, val valeur: Int, val min: Int, val max: Int) {
    PAR_JOUR("SMS par jour, au plus", "Par carte SIM.", "", Entraide.LIMITE_MAX, 1, Entraide.LIMITE_MAX),
    PAR_HEURE("SMS par heure", "", "", Entraide.PAR_HEURE, 1, Entraide.PAR_HEURE),
    TOTAL_PAR_JOUR("SMS par jour, personnels compris", "Au-delà, l’aide s’arrête.", "", Entraide.TOTAL_PAR_JOUR, 1, Entraide.TOTAL_PAR_JOUR),
    DESTINATAIRES_PAR_JOUR("Destinataires par jour", "Par carte SIM.", "", Entraide.DESTINATAIRES_PAR_JOUR, 1, Entraide.DESTINATAIRES_PAR_JOUR),
    INCONNUS_PAR_JOUR("SMS demandés à des inconnus", "Par personne et par jour. 0 les désactive.", "", Entraide.INCONNUS_PAR_JOUR, 0, 100),
    SEUIL("Signalements avant suspension", "De personnes différentes", "", 3, 2, 20),
    PERIODE("Pendant", "", "jours", 30, 1, 30),
    SUSPENSION("Durée de la suspension automatique", "", "jours", 7, 1, 30),
}

@Component
class Regles(private val base: Base) {
    @Volatile private var valeurs: Map<String, Int>? = null

    operator fun get(r: Regle): Int = (valeurs ?: lire().also { valeurs = it })[r.name] ?: r.valeur

    fun limites() = Entraide.Limites(get(Regle.PAR_JOUR), get(Regle.PAR_HEURE), get(Regle.TOTAL_PAR_JOUR), get(Regle.DESTINATAIRES_PAR_JOUR))

    private fun lire() = base.jdbc.sql("SELECT nom, valeur FROM reglage").query { l, _ -> l.getString("nom") to l.getString("valeur").toInt() }.list().toMap()

    /** À appeler dans une écriture. */
    fun changer(r: Regle, v: Int) {
        base.jdbc.sql("INSERT INTO reglage VALUES (:n, :v) ON CONFLICT (nom) DO UPDATE SET valeur = excluded.valeur").param("n", r.name).param("v", v.toString()).update()
        oublier()
    }

    fun oublier() { valeurs = null }
}

/** Ce que les administrateurs, et le serveur seul, ont décidé. Rien ne s'y efface. */
@Component
class Journal(private val base: Base) {
    class Ligne(val date: Instant, val qui: String, val action: String, val raison: String)

    fun noter(administrateur: Long?, action: String, raison: String, date: Instant) {
        base.jdbc.sql("INSERT INTO journal(id_administrateur, action, raison, date) VALUES (:a, :x, :r, :t)")
            .param("a", administrateur, java.sql.Types.BIGINT).param("x", action).param("r", raison).param("t", date.sql()).update()
    }

    fun lire(page: Int): List<Ligne> = base.jdbc.sql(
        "SELECT j.*, a.nom FROM journal j LEFT JOIN administrateur a USING (id_administrateur) ORDER BY j.date DESC, j.id_ligne DESC LIMIT ${PAR_PAGE + 1} OFFSET :o",
    ).param("o", page * PAR_PAGE).query { l, _ -> Ligne(l.instant("date")!!, l.getString("nom") ?: "Automatique", l.getString("action"), l.getString("raison")) }.list()

    companion object { const val PAR_PAGE = 50 }
}
