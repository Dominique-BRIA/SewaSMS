package sewachat.serveur

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Decision(val libelle: String, val jours: Int?) {
    SUSPENDRE_30("Suspendre 30 jours", 30), SUSPENDRE_7("Suspendre 7 jours", 7), AVERTIR("Avertir", null), CLASSER("Classer sans suite", null), BLOQUER("Bloquer", null)
}

class Dossier(val membre: Long, val motif: String, val auteurs: Int, val suspendu: Boolean)
class SignalementVu(val titre: String, val copie: String?, val preuve: String)
class Fiche(val membre: Long, val resume: String, val signalements: List<SignalementVu>, val sanctionne: Boolean)
class SanctionLigne(val id: Long, val membre: Long, val type: String, val raison: String, val par: String, val fin: String, val automatique: Boolean, val levable: Boolean)
class ContestationVue(val id: Long, val membre: Long, val resume: String, val texte: String, val signalements: Int)

/** Les décisions des administrateurs. Chacune est inscrite au journal, avec sa raison. */
@Service
class Gestion(private val base: Base, private val reveil: Reveil, private val regles: Regles, private val journal: Journal) {
    private val sql get() = base.jdbc

    fun aExaminer() = compter("SELECT count(DISTINCT id_vise) FROM signalement WHERE date_decision IS NULL")
    fun sansReponse() = compter("SELECT count(*) FROM contestation WHERE reponse IS NULL")
    private fun compter(q: String) = sql.sql(q).query(Int::class.java).single()

    /** Les plus urgents d'abord : déjà suspendus, puis menaces et escroqueries, puis les plus signalés. */
    fun dossiers(): List<Dossier> = base.lire { maintenant ->
        sql.sql(
            """SELECT id_vise, count(DISTINCT id_auteur) AS auteurs, mode() WITHIN GROUP (ORDER BY motif) AS motif, bool_or(motif IN ('MENACE', 'ESCROQUERIE')) AS grave,
                 sanctionne(id_vise, :t) AS suspendu FROM signalement WHERE date_decision IS NULL GROUP BY id_vise ORDER BY suspendu DESC, grave DESC, auteurs DESC, min(date) LIMIT 200""",
        ).param("t", maintenant.sql()).query { l, _ -> Dossier(l.getLong("id_vise"), motif(l.getString("motif")), l.getInt("auteurs"), l.getBoolean("suspendu")) }.list()
    }

    fun fiche(membre: Long): Fiche? = base.lire { maintenant ->
        if (sql.sql("SELECT count(*) FROM membre WHERE id_membre = :m").param("m", membre).query(Int::class.java).single() == 0) return@lire null
        val t = maintenant.sql()
        val enCours = sql.sql("SELECT type, date_fin FROM sanction WHERE id_membre = :m AND type <> 'AVERTISSEMENT' AND date_debut <= :t AND (date_fin IS NULL OR date_fin > :t) ORDER BY date_fin DESC NULLS FIRST LIMIT 1")
            .param("m", membre).param("t", t).query { l, _ -> resume(l.getString("type"), l.instant("date_fin")) }.optional().orElse(null)
        val total = sql.sql("SELECT count(*) FROM sanction WHERE id_membre = :m").param("m", membre).query(Int::class.java).single() - if (enCours != null) 1 else 0
        val avant = when (total) { 0 -> "Aucune sanction"; 1 -> "1 sanction"; else -> "$total sanctions" } + if (enCours != null) " avant celle-ci." else " jusqu’ici."
        val signalements = sql.sql("SELECT motif, date, copie, preuve FROM signalement WHERE id_vise = :m AND (date_decision IS NULL OR id_sanction IN (SELECT id_sanction FROM sanction WHERE id_membre = :m AND (date_fin IS NULL OR date_fin > :t))) ORDER BY date DESC LIMIT 50")
            .param("m", membre).param("t", t).query { l, _ -> SignalementVu("${motif(l.getString("motif"))}, le ${jour(l.instant("date")!!)}", l.getBytes("copie")?.let(::lisible), l.getString("preuve")) }.list()
        Fiche(membre, listOfNotNull(enCours, avant).joinToString(" "), signalements, enCours != null)
    }

    /** Remplace la sanction en cours, s'il y en a une, et clôt les signalements. */
    fun decider(admin: Long, membre: Long, d: Decision, raison: String) = base.ecrire { maintenant ->
        val texte = verifier(raison)
        val existe = sql.sql("SELECT count(*) FROM membre WHERE id_membre = :m").param("m", membre).query(Int::class.java).single()
        if (existe == 0) refuser("INCONNU", HttpStatus.NOT_FOUND)
        val t = maintenant.sql()
        if (d == Decision.AVERTIR || d == Decision.CLASSER)
            // La suspension automatique attendait une décision : elle s'arrête. Une sanction décidée se lève à part.
            sql.sql("UPDATE sanction SET date_fin = :t WHERE id_membre = :m AND type = 'PROVISOIRE' AND date_fin > :t").param("t", t).param("m", membre).update()
        else sql.sql("UPDATE sanction SET date_fin = :t WHERE id_membre = :m AND type <> 'AVERTISSEMENT' AND (date_fin IS NULL OR date_fin > :t)").param("t", t).param("m", membre).update()
        val type = when (d) { Decision.AVERTIR -> "AVERTISSEMENT"; Decision.BLOQUER -> "BLOCAGE"; Decision.CLASSER -> null; else -> "SUSPENSION" }
        val sanction = type?.let {
            sql.sql("INSERT INTO sanction(id_membre, id_administrateur, type, raison, date_debut, date_fin) VALUES (:m, :a, :y, :r, :t, :f) RETURNING id_sanction")
                .param("m", membre).param("a", admin).param("y", it).param("r", texte).param("t", t)
                .param("f", d.jours?.let { j -> (maintenant + Duration.ofDays(j.toLong())).sql() }, java.sql.Types.TIMESTAMP_WITH_TIMEZONE).query(Long::class.java).single()
        }
        sql.sql("UPDATE signalement SET date_decision = :t, id_sanction = coalesce(:s, id_sanction) WHERE id_vise = :m AND date_decision IS NULL")
            .param("t", t).param("s", sanction, java.sql.Types.BIGINT).param("m", membre).update()
        val action = when (d) {
            Decision.AVERTIR -> "Avertissement au membre $membre"
            Decision.BLOQUER -> "Blocage du membre $membre"
            Decision.CLASSER -> "Signalements du membre $membre classés sans suite"
            else -> "Suspension du membre $membre, ${d.jours} jours"
        }
        journal.noter(admin, action, texte, maintenant)
        reveil.prevenir(membre)
    }

    fun sanctions(enCours: Boolean): List<SanctionLigne> = base.lire { maintenant ->
        sql.sql(
            """SELECT s.*, a.nom FROM sanction s LEFT JOIN administrateur a USING (id_administrateur)
               WHERE (s.type <> 'AVERTISSEMENT' AND (s.date_fin IS NULL OR s.date_fin > :t)) = :c ORDER BY s.date_debut DESC LIMIT 200""",
        ).param("t", maintenant.sql()).param("c", enCours).query { l, _ ->
            val type = l.getString("type")
            val fin = l.instant("date_fin")
            val libelle = when (type) {
                "PROVISOIRE" -> "Suspension automatique"
                "AVERTISSEMENT" -> "Avertissement"
                "BLOCAGE" -> "Blocage"
                else -> "Suspension"
            }
            SanctionLigne(l.getLong("id_sanction"), l.getLong("id_membre"), libelle, l.getString("raison"), l.getString("nom") ?: "Automatique",
                if (type == "AVERTISSEMENT") jour(l.instant("date_debut")!!) else fin?.let(::jour) ?: "Sans fin", type == "PROVISOIRE", enCours)
        }.list()
    }

    fun lever(admin: Long, id: Long, raison: String) = base.ecrire { maintenant -> lever(admin, id, verifier(raison), maintenant) }

    private fun lever(admin: Long, id: Long, raison: String, maintenant: Instant) {
        val membre = sql.sql("UPDATE sanction SET date_fin = :t WHERE id_sanction = :id AND type <> 'AVERTISSEMENT' AND (date_fin IS NULL OR date_fin > :t) RETURNING id_membre")
            .param("t", maintenant.sql()).param("id", id).query(Long::class.java).optional().orElse(null) ?: return
        // Ces signalements ont été examinés : ils ne doivent pas suspendre la personne une seconde fois.
        sql.sql("UPDATE signalement SET date_decision = :t WHERE id_vise = :m AND date_decision IS NULL").param("t", maintenant.sql()).param("m", membre).update()
        journal.noter(admin, "Sanction du membre $membre levée", raison, maintenant)
        reveil.prevenir(membre)
    }

    fun contestations(): List<ContestationVue> = base.lire { maintenant ->
        sql.sql(
            """SELECT c.*, s.id_membre, s.type, s.date_fin, (SELECT count(*) FROM signalement g WHERE g.id_sanction = s.id_sanction) AS signalements
               FROM contestation c JOIN sanction s USING (id_sanction) WHERE c.reponse IS NULL ORDER BY c.date""",
        ).query { l, _ ->
            val fin = l.instant("date_fin")
            val etat = if (fin != null && fin <= maintenant) "Sanction terminée le ${jour(fin)}." else resume(l.getString("type"), fin)
            ContestationVue(l.getLong("id_contestation"), l.getLong("id_membre"), "$etat Contestée le ${jour(l.instant("date")!!)}.", l.getString("texte"), l.getInt("signalements"))
        }.list()
    }

    fun repondre(admin: Long, id: Long, reponse: String, lever: Boolean) = base.ecrire { maintenant ->
        val texte = verifier(reponse)
        class Cible(val sanction: Long, val membre: Long)
        val c = sql.sql("UPDATE contestation c SET reponse = :r, date_reponse = :t FROM sanction s WHERE c.id_contestation = :id AND c.reponse IS NULL AND s.id_sanction = c.id_sanction RETURNING c.id_sanction, s.id_membre")
            .param("r", texte).param("t", maintenant.sql()).param("id", id).query { l, _ -> Cible(l.getLong("id_sanction"), l.getLong("id_membre")) }.optional().orElse(null) ?: return@ecrire
        if (lever) lever(admin, c.sanction, texte, maintenant)
        else journal.noter(admin, "Sanction du membre ${c.membre} maintenue", texte, maintenant)
        reveil.prevenir(c.membre)
    }

    fun regler(admin: Long, valeurs: Map<Regle, Int>, raison: String) = base.ecrire { maintenant ->
        val changees = valeurs.filter { (r, v) -> regles[r] != v }
        if (changees.isEmpty()) return@ecrire
        val texte = verifier(raison)
        for ((r, v) in changees) {
            if (v !in r.min..r.max) refuser("VALEUR", HttpStatus.BAD_REQUEST)
            journal.noter(admin, "Réglage : ${r.libelle}, de ${regles[r]} à $v", texte, maintenant)
        }
        for ((r, v) in changees) regles.changer(r, v)
    }

    private fun verifier(raison: String) = raison.trim().also { if (it.isEmpty() || it.length > 1000) refuser("RAISON", HttpStatus.BAD_REQUEST) }

    private fun resume(type: String, fin: Instant?) = when (type) {
        "PROVISOIRE" -> "Suspension automatique jusqu’au ${jour(fin!!)}."
        "BLOCAGE" -> "Blocage sans limite de durée."
        else -> "Suspension jusqu’au ${jour(fin!!)}."
    }

    /** Le contenu tel que le téléphone l'a transmis : un octet de format, puis le message. */
    private fun lisible(copie: ByteArray): String = when (copie.firstOrNull()?.toInt()?.and(0x0F)) {
        1 -> "« ${String(copie, 1, copie.size - 1)} »"
        2, 3 -> "Une photo est jointe. Elle ne peut pas encore s’afficher ici."
        7 -> "Un message vocal est joint. Il ne peut pas encore s’écouter ici."
        else -> "Contenu illisible."
    }

    companion object {
        private val DOUALA = ZoneId.of("Africa/Douala")
        private val JOUR = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.FRANCE).withZone(DOUALA)
        private val INSTANT = DateTimeFormatter.ofPattern("d MMM yyyy, HH 'h' mm", Locale.FRANCE).withZone(DOUALA)
        fun jour(i: Instant): String = JOUR.format(i).replace(Regex("^1 "), "1er ")
        fun instant(i: Instant): String = INSTANT.format(i)
        fun motif(m: String) = when (m) { "MENACE" -> "Menace"; "ESCROQUERIE" -> "Escroquerie"; "INDESIRABLE" -> "Indésirable"; else -> "Autre" }
    }
}

@Controller
@RequestMapping("/gestion")
class PagesGestion(private val administrateurs: Administrateurs, private val gestion: Gestion, private val regles: Regles, private val journal: Journal) {

    @ModelAttribute
    fun commun(m: Model, @RequestAttribute(required = false) session: SessionAdmin?) {
        if (session == null) return
        m.addAttribute("admin", session)
        m.addAttribute("aExaminer", gestion.aExaminer())
        m.addAttribute("sansReponse", gestion.sansReponse())
    }

    @GetMapping("", "/")
    fun accueil() = "redirect:/gestion/signalements"

    // ------------------------------------------------------------------ Connexion

    @GetMapping("/connexion")
    fun connexion() = if (administrateurs.aucun) "redirect:/gestion/installation" else "gestion/connexion"

    @PostMapping("/connexion")
    fun connecter(@RequestAttribute origine: Origine, @RequestParam nom: String, @RequestParam motDePasse: String, m: Model, r: HttpServletResponse): String = try {
        ouvrir(administrateurs.connecter(nom, motDePasse, origine), origine, r)
    } catch (e: Refus) {
        m.addAttribute("nom", nom)
        m.addAttribute("erreur", expliquer(e))
        "gestion/connexion"
    }

    private fun expliquer(e: Refus) = when (e.raison) {
        "BLOQUE" -> "Trop d’essais. Attendez 15 minutes."
        "IDENTIFIANTS" -> "Connexion refusée. Vérifiez le nom et le mot de passe."
        "ANCIEN" -> "Le mot de passe actuel est faux."
        "FAIBLE" -> "Ce mot de passe est trop facile à deviner pour Internet. Changez-le depuis l’ordinateur, avec gestion.bat."
        else -> e.raison
    }

    @PostMapping("/deconnexion")
    fun deconnecter(@RequestAttribute origine: Origine, q: HttpServletRequest, r: HttpServletResponse): String {
        administrateurs.deconnecter(q.cookies?.firstOrNull { it.name == AccesGestion.COOKIE }?.value)
        r.addCookie(AccesGestion.cookie(AccesGestion.COOKIE, "", 0, origine))
        return "redirect:/gestion/connexion"
    }

    @GetMapping("/compte")
    fun compte() = "gestion/compte"

    @PostMapping("/compte")
    fun changer(@RequestAttribute origine: Origine, @RequestAttribute session: SessionAdmin, @RequestParam ancien: String, @RequestParam nouveau: String, m: Model, r: HttpServletResponse, a: RedirectAttributes): String = try {
        ouvrir(administrateurs.changer(session, ancien, nouveau, origine), origine, r)
        a.addFlashAttribute("fait", "Mot de passe changé. Les autres appareils sont déconnectés.")
        "redirect:/gestion/compte"
    } catch (e: Refus) {
        m.addAttribute("erreur", expliquer(e))
        "gestion/compte"
    }

    /** [code] : donné par la machine du serveur dans l'adresse de la page, ou recopié à la main. */
    @GetMapping("/installation")
    fun installation(@RequestParam(required = false) code: String?, m: Model): String {
        if (!administrateurs.aucun) return "redirect:/gestion/connexion"
        if (code != null) verifier(code, m)
        return "gestion/installation"
    }

    @PostMapping("/installation")
    fun installer(@RequestAttribute origine: Origine, @RequestParam installation: String, @RequestParam nom: String?, @RequestParam motDePasse: String?, m: Model, r: HttpServletResponse): String {
        if (!administrateurs.aucun) return "redirect:/gestion/connexion"
        if (!verifier(installation, m) || nom == null || motDePasse == null) return "gestion/installation"
        val erreur = administrateurs.installer(installation, nom, motDePasse) ?: return ouvrir(administrateurs.connecter(nom, motDePasse, origine), origine, r)
        m.addAttribute("erreur", erreur)
        m.addAttribute("nom", nom)
        return "gestion/installation"
    }

    private fun verifier(code: String, m: Model): Boolean {
        val permis = administrateurs.installationPermise(code)
        if (permis) m.addAttribute("installation", code)
        else m.addAttribute("erreur", if (administrateurs.bloque(Administrateurs.LOCALE)) "Trop d’essais. Attendez 15 minutes." else "Code d’installation faux.")
        return permis
    }

    private fun ouvrir(session: String, o: Origine, r: HttpServletResponse): String {
        r.addCookie(AccesGestion.cookie(AccesGestion.COOKIE, session, -1, o))
        r.addCookie(AccesGestion.cookie(AccesGestion.APPAREIL, administrateurs.marque(administrateurs.session(session)!!.id), 400 * 86_400, o))
        return "redirect:/gestion/signalements"
    }

    // ------------------------------------------------------------------ Pages

    @GetMapping("/signalements")
    fun signalements(@RequestParam(required = false) membre: Long?, m: Model): String {
        val dossiers = gestion.dossiers()
        m.addAttribute("dossiers", dossiers)
        m.addAttribute("fiche", (membre ?: dossiers.firstOrNull()?.membre)?.let { gestion.fiche(it) })
        m.addAttribute("decisions", Decision.entries)
        return "gestion/signalements"
    }

    @PostMapping("/membres/{membre}")
    fun decider(@RequestAttribute session: SessionAdmin, @PathVariable membre: Long, @RequestParam decision: Decision, @RequestParam raison: String, a: RedirectAttributes): String {
        gestion.decider(session.id, membre, decision, raison)
        a.addFlashAttribute("fait", "Décision enregistrée pour le membre $membre.")
        return "redirect:/gestion/signalements"
    }

    @GetMapping("/sanctions")
    fun sanctions(@RequestParam(defaultValue = "false") passees: Boolean, m: Model): String {
        m.addAttribute("passees", passees)
        m.addAttribute("sanctions", gestion.sanctions(!passees))
        return "gestion/sanctions"
    }

    @PostMapping("/sanctions/{id}/levee")
    fun lever(@RequestAttribute session: SessionAdmin, @PathVariable id: Long, @RequestParam raison: String, a: RedirectAttributes): String {
        gestion.lever(session.id, id, raison)
        a.addFlashAttribute("fait", "Sanction levée.")
        return "redirect:/gestion/sanctions"
    }

    @GetMapping("/contestations")
    fun contestations(m: Model): String {
        m.addAttribute("contestations", gestion.contestations())
        return "gestion/contestations"
    }

    @PostMapping("/contestations/{id}")
    fun repondre(@RequestAttribute session: SessionAdmin, @PathVariable id: Long, @RequestParam reponse: String, @RequestParam lever: Boolean, a: RedirectAttributes): String {
        gestion.repondre(session.id, id, reponse, lever)
        a.addFlashAttribute("fait", "Réponse envoyée.")
        return "redirect:/gestion/contestations"
    }

    class ValeurRegle(val regle: Regle, val valeur: Int)

    @GetMapping("/reglages")
    fun reglages(m: Model): String {
        val v = Regle.entries.map { ValeurRegle(it, regles[it]) }
        m.addAttribute("telephones", v.take(4))
        m.addAttribute("demandes", v.drop(4))
        return "gestion/reglages"
    }

    @PostMapping("/reglages")
    fun regler(@RequestAttribute session: SessionAdmin, @RequestParam valeurs: Map<String, String>, a: RedirectAttributes): String {
        val v = Regle.entries.associateWith { valeurs[it.name]?.trim()?.toIntOrNull() ?: refuser("VALEUR", HttpStatus.BAD_REQUEST) }
        gestion.regler(session.id, v, valeurs["raison"].orEmpty())
        a.addFlashAttribute("fait", "Réglages enregistrés.")
        return "redirect:/gestion/reglages"
    }

    class LigneVue(val date: String, val qui: String, val action: String, val raison: String)

    @GetMapping("/journal")
    fun journal(@RequestParam(defaultValue = "0") page: Int, m: Model): String {
        val p = maxOf(0, page)
        val lignes = journal.lire(p).map { LigneVue(Gestion.instant(it.date), it.qui, it.action, it.raison) }
        m.addAttribute("lignes", lignes.take(Journal.PAR_PAGE))
        m.addAttribute("page", p)
        m.addAttribute("suite", lignes.size > Journal.PAR_PAGE)
        return "gestion/journal"
    }

    /** Une valeur refusée ici vient d'un formulaire modifié à la main ou resté vide. */
    @ExceptionHandler(Refus::class)
    fun refus(e: Refus, q: HttpServletRequest, a: RedirectAttributes): String {
        a.addFlashAttribute("erreur", when (e.raison) { "RAISON" -> "Écrivez une raison, de 1000 caractères au plus."; "VALEUR" -> "Une valeur est hors des limites permises."; else -> "Cet élément n’existe plus." })
        val page = q.requestURI.split('/')[2]
        return "redirect:/gestion/" + if (page == "membres") "signalements" else page
    }
}
