package sewachat.liaison

import org.json.JSONArray
import org.json.JSONObject
import sewachat.protocole.*
import java.io.IOException
import java.util.Calendar
import java.util.UUID

enum class Aide { NON, FAMILLE, TOUS }

/** La carte qui envoie les SMS. [cle] la distingue des autres cartes de ce téléphone. */
class CarteSim(val cle: String, val reseau: String)

class Sanction(val id: Long, val type: String, val raison: String, val fin: Long?, val contestee: Boolean, val reponse: String?) {
    /** Un avertissement ne retire rien. */
    val suspend get() = type != "AVERTISSEMENT"
}

/** [reciproque] : chacun a l'autre dans sa famille. */
class Membre(val cle: String, val reciproque: Boolean, val active: Boolean)

/** Une demande refusée par le serveur. */
class Refus(val raison: String) : Exception(raison)

/** Ce que le téléphone offre à la liaison. */
interface Hote {
    fun contacts(): List<Contact>
    fun estProche(numero: String): Boolean
    /** Null si aucune carte ne peut envoyer, ou si SewaSMS n'est pas l'application SMS du téléphone. */
    fun carte(): CarteSim?
    /** L'état de l'entraide a changé : les écrans le relisent. */
    fun nouvelEtat() {}
    /** Des SMS sont à envoyer pour quelqu'un d'autre. */
    fun relais() {}
    /** Il y a quelque chose à dire au serveur. */
    fun aPousser() {}
    /** Le serveur n'a pas voulu d'un message. */
    fun refus(numero: String, raison: String) {}
}

/**
 * Le lien entre ce téléphone et le serveur d'entraide.
 * [pousser] dit ce qui a changé ici, [ecouter] apprend ce qui a changé là-bas : deux fils peuvent les appeler en même temps.
 */
class Liaison(
    private val client: Client,
    private val cles: Cles,
    private val moteur: () -> Moteur,
    private val registre: Registre,
    private val memoire: Memoire,
    private val hote: Hote,
    private val horloge: () -> Long,
) {
    @Volatile private var dernierContact = 0L
    @Volatile private var pause = 0L
    private var refusDeSuite = 0
    private var derniereCarte = ""
    private var dateCarte = 0L
    private val vues = LinkedHashSet<Long>()

    /** Distinct du verrou de [pousser] : l'envoi des SMS n'attend jamais le réseau. */
    private val verrou = Any()

    // ------------------------------------------------------------------ État

    /** Le numéro est vérifié, et l'utilisateur veut se servir de l'entraide. */
    val active get() = memoire.lire(NUMERO) != null
    val numero get() = memoire.lire(NUMERO)
    val aide get() = memoire.lire(AIDE)?.let { a -> Aide.entries.firstOrNull { it.name == a } } ?: Aide.NON
    val limite get() = memoire.lire(LIMITE)?.toIntOrNull() ?: Entraide.LIMITE_DEFAUT
    val enLigne get() = active && horloge() - dernierContact in 0..CONNECTE

    val sanction: Sanction? get() = memoire.lire(SANCTION)?.let { lireSanction(JSONObject(it)) }?.takeIf { it.fin == null || it.fin > horloge() }

    /** La réponse à une contestation, une fois la sanction levée. */
    val reponse: String? get() = memoire.lire(REPONSE)

    private val limites get() = memoire.lire(LIMITES)?.split(',')?.map { it.toInt() }?.let { Entraide.Limites(it[0], it[1], it[2], it[3]).prudentes() } ?: Entraide.Limites()
    val limiteMax get() = limites.parJour

    val famille: List<Membre> get() = memoire.lire(FAMILLE)?.let { JSONArray(it) }?.objets().orEmpty()
        .map { Membre(it.getString("cle"), it.getBoolean("reciproque"), it.getBoolean("active")) }

    fun aider(aide: Aide, limite: Int) {
        memoire.ecrire(AIDE, aide.name)
        memoire.ecrire(LIMITE, limite.coerceIn(1, Entraide.LIMITE_MAX).toString())
        pause = 0
        hote.nouvelEtat()
        hote.aPousser()
    }

    /** N'efface pas la personne du serveur : une sanction ne s'efface pas en quittant l'entraide. */
    fun quitter() {
        // Sans attendre : si le serveur est injoignable, il cessera seul de solliciter ce téléphone.
        runCatching { client.envoyer("PUT", "/v1/cartes", JSONArray()) }
        runCatching { client.envoyer("PUT", "/v1/reveil", JSONObject()) }
        for (n in listOf(NUMERO, AIDE, DEMANDE, FAMILLE, EMPREINTE, DATE_FAMILLE, JETON_DIT)) memoire.ecrire(n, null)
        dernierContact = 0
        hote.nouvelEtat()
    }

    // ------------------------------------------------------------------ Vérification du numéro

    /** Rend le texte que ce téléphone doit s'envoyer à lui-même. */
    fun demanderCode(numero: String): String {
        val r = reussie(client.envoyer("POST", "/v1/activation", JSONObject().put("numero", numero)))
        val code = r.objet.texteOuNul("code") ?: throw Refus("INDISPONIBLE")
        memoire.ecrire(DEMANDE, JSONObject().put("numero", numero).put("code", code).toString())
        return "SewaSMS vérifie ce numéro : $code. Aucune action nécessaire."
    }

    fun annulerVerification() = memoire.ecrire(DEMANDE, null)

    /** Vrai si ce SMS est celui de la vérification : il ne doit pas s'afficher comme un message. */
    fun estVerification(texte: String): Boolean {
        val code = CODE.find(texte)?.groupValues?.get(1) ?: return false
        return memoire.lire(DEMANDE)?.let { JSONObject(it).getString("code") } == code
    }

    /**
     * Le SMS de vérification est arrivé de [expediteur]. S'il vient d'un autre numéro que celui demandé,
     * ce téléphone a deux cartes et l'utilisateur a écrit le numéro de l'autre.
     */
    fun verificationRecue(expediteur: String) {
        val d = memoire.lire(DEMANDE)?.let { JSONObject(it) } ?: throw Refus("CODE_EXPIRE")
        if (d.getString("numero") != expediteur) {
            memoire.ecrire(DEMANDE, null)
            throw Refus("AUTRE_CARTE")
        }
        reussie(client.envoyer("POST", "/v1/activation/code", JSONObject().put("code", d.getString("code"))))
        memoire.ecrire(NUMERO, expediteur)
        memoire.ecrire(JETON_DIT, null)
        memoire.ecrire(DEMANDE, null)
        hote.nouvelEtat()
        hote.aPousser()
    }

    // ------------------------------------------------------------------ Du téléphone vers le serveur

    fun noterRecu(id: ByteArray) = retenir(RECUS, id)
    fun noterAnnule(id: ByteArray) = retenir(ANNULES, id)

    private fun retenir(liste: String, id: ByteArray) {
        if (!active) return
        synchronized(memoire) { memoire.ecrire(liste, (elements(liste) + hex(id)).distinct().takeLast(200).joinToString(",")) }
        hote.aPousser()
    }

    private fun elements(liste: String) = memoire.lire(liste)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()
    private fun oublier(liste: String, faits: Collection<String>) = synchronized(memoire) {
        memoire.ecrire(liste, (elements(liste) - faits.toSet()).joinToString(",").ifEmpty { null })
    }

    /** Retire ce contact de la famille. Le serveur l'apprend dès que possible. */
    fun retirer(cle: ByteArray) {
        synchronized(memoire) { memoire.ecrire(RETIRES, (elements(RETIRES) + b64(cle)).distinct().joinToString(",")) }
        hote.aPousser()
    }

    fun remettre(cle: ByteArray) {
        oublier(RETIRES, listOf(b64(cle)))
        hote.aPousser()
    }

    /** Dit au serveur tout ce qui a changé. Lève une [IOException] s'il est injoignable : il suffit de recommencer plus tard. */
    @Synchronized
    fun pousser() {
        if (!active) {
            for (t in moteur().aConfier()) moteur().suivre(t.id, if (t.internet) SuiviRelais.EXPIRE else SuiviRelais.REFUSE)
            return
        }
        try {
            declarerFamille()
            declarerCarte()
            declarerJeton()
            annoncerResultats()
            elements(RECUS).takeIf { it.isNotEmpty() }?.let { l ->
                reussie(client.envoyer("POST", "/v1/recus", JSONArray(l.map { b64(octetsHex(it)) })))
                oublier(RECUS, l)
            }
            for (id in elements(ANNULES)) {
                reussie(client.envoyer("DELETE", "/v1/messages/$id"))
                oublier(ANNULES, listOf(id))
            }
            for (t in moteur().aConfier()) if (t.prochain == 0) deposer(t) else completer(t)
            joint()
        } catch (e: Refus) {
            if (e.raison != "NON_ACTIVE") throw IOException(e)
            // Ce numéro a été repris par un autre téléphone.
            quitter()
        } catch (e: IOException) {
            // Personne n'attend une heure un message qui devait passer par Internet : il part en SMS.
            for (t in moteur().aConfier()) if (t.internet) moteur().suivre(t.id, SuiviRelais.EXPIRE)
            throw e
        }
    }

    private fun joint() {
        val avant = enLigne
        dernierContact = horloge()
        if (!avant) hote.nouvelEtat()
    }

    private fun reussie(r: Reponse): Reponse {
        if (r.ok) return r
        if (r.statut == 429 && r.erreur == "TROP_DE_DEMANDES") throw IOException("Trop de demandes")
        throw Refus(r.erreur?.ifEmpty { null } ?: "INCONNU")
    }

    private fun declarerFamille() {
        val proches = hote.contacts().filter { it.peutEcrire && it.clePublique != null && hote.estProche(it.numero) }.take(300)
        val retires = elements(RETIRES)
        val empreinte = empreinte(proches, retires)
        val age = horloge() - (memoire.lire(DATE_FAMILLE)?.toLongOrNull() ?: 0)
        // Un proche peut nous ajouter à tout moment : on regarde plus souvent tant qu'un lien n'est pas réciproque.
        val connus = famille.filter { it.reciproque }.map { it.cle }.toSet()
        val patience = if (proches.all { b64(it.clePublique!!) in connus }) 6 * HEURE else 10 * Moteur.MINUTE
        if (empreinte == memoire.lire(EMPREINTE) && age in 0..patience) return
        val r = reussie(
            client.envoyer(
                "PUT", "/v1/famille",
                JSONObject().put("proches", JSONArray(proches.map { c -> JSONObject().put("cle", b64(c.clePublique!!)).also { o -> c.attestation?.let { o.put("attestation", b64(it)) } } }))
                    .put("retires", JSONArray(retires)),
            ),
        ).liste
        for (m in r.objets()) m.texteOuNul("attestation")?.let { moteur().attestationRecue(octets(m.getString("cle")), octets(it)) }
        for (c in proches) if (c.dateAttestation == 0L) moteur().attestationDeposee(c.numero)
        memoire.ecrire(FAMILLE, JSONArray(r.objets().map { JSONObject().put("cle", it.getString("cle")).put("reciproque", it.getBoolean("reciproque")).put("active", it.getBoolean("active")) }).toString())
        memoire.ecrire(EMPREINTE, empreinte)
        memoire.ecrire(DATE_FAMILLE, horloge().toString())
        lireEtat()
        hote.nouvelEtat()
    }

    /** L'attestation reçue ne compte que par sa présence : le serveur en rend une nouvelle à chaque fois. */
    private fun empreinte(proches: List<Contact>, retires: List<String>) =
        hex(hmac(cles.publique, (proches.map { b64(it.clePublique!!) }.sorted() + "|" + retires.sorted()).joinToString(",").toByteArray()))

    /** Redemande la famille au serveur, même si rien n'a changé ici. */
    fun relireFamille() {
        memoire.ecrire(DATE_FAMILLE, null)
        hote.aPousser()
    }

    private fun declarerCarte() {
        val c = hote.carte()
        val cartes = JSONArray()
        var etat = "aucune"
        if (c != null) {
            val sim = sim(c)
            val jour = debutDuJour()
            val envois = registre.envois(jour).filter { it.sim == sim }
            val relayes = envois.count { it.aide != null }
            val aideUtile = if (horloge() < pause) Aide.NON else aide
            etat = "$sim $aideUtile $limite ${c.reseau} $jour $relayes"
            cartes.put(
                JSONObject().put("id", sim).put("reseau", c.reseau).put("aide", aideUtile.name).put("limite", limite)
                    .put("relayesJour", relayes).put("personnelsJour", envois.size - relayes).put("debutJour", jour + client.decalage),
            )
        }
        if (etat == derniereCarte && horloge() - dateCarte in 0..HEURE) return
        reussie(client.envoyer("PUT", "/v1/cartes", cartes))
        derniereCarte = etat
        dateCarte = horloge()
    }

    /** L'adresse de ce téléphone chez le service qui le réveille, ou null s'il ne doit plus l'être. */
    var jetonReveil: String?
        get() = memoire.lire(JETON)
        set(v) {
            if (v == jetonReveil) return
            memoire.ecrire(JETON, v)
            hote.aPousser()
        }

    private fun declarerJeton() {
        val jeton = jetonReveil
        if (jeton == memoire.lire(JETON_DIT)) return
        reussie(client.envoyer("PUT", "/v1/reveil", JSONObject().put("jeton", jeton)))
        memoire.ecrire(JETON_DIT, jeton)
    }

    private fun deposer(t: Transfert) {
        val d = moteur().depot(t.id) ?: return
        try {
            val enveloppes = JSONArray()
            if (!t.internet) {
                val p = reussie(client.envoyer("POST", "/v1/relais", JSONObject().put("destinataire", b64(d.destinataire)).put("nombre", d.aEnvoyer))).objet
                for (r in p.getJSONArray("relais").objets())
                    Enveloppe.fermer(octets(r.getString("cle")), d.id, t.numero)?.let { enveloppes.put(JSONObject().put("sim", r.getString("sim")).put("donnees", b64(it))) }
            }
            val r = reussie(
                client.envoyer(
                    "POST", "/v1/messages",
                    JSONObject().put("id", b64(d.id)).put("destinataire", b64(d.destinataire)).put("k", d.k).put("aEnvoyer", d.aEnvoyer)
                        .put("engagement", b64(d.engagement)).put("fragments", JSONArray(d.fragments.map(::b64))).put("enveloppes", enveloppes).put("relais", !t.internet),
                ),
            )
            val etat = r.objet.getString("etat")
            // D'abord la marque « confié » : un état plus avancé ne s'applique qu'ensuite.
            if (etat != "EXPIRE") moteur().suivre(t.id, SuiviRelais.CONFIE)
            suivi(etat)?.let { moteur().suivre(t.id, it) }
        } catch (e: Refus) {
            if (e.raison == "NON_ACTIVE") throw e
            // Trop de messages en cours : celui-ci attend son tour.
            if (e.raison == "TROP_DE_MESSAGES" && !t.internet) return
            moteur().suivre(t.id, SuiviRelais.REFUSE)
            if (!t.internet) hote.refus(t.numero, e.raison)
            if (e.raison == "SANCTIONNE") lireEtat()
            if (e.raison == "PAS_PROCHE") memoire.ecrire(DATE_FAMILLE, null)
        }
    }

    /** Le destinataire a perdu des SMS : la réserve sert. */
    private fun completer(t: Transfert) {
        val d = moteur().depot(t.id) ?: return
        val nombre = (t.objectif - t.prochain).coerceIn(1, 64)
        try {
            val p = reussie(client.envoyer("POST", "/v1/relais", JSONObject().put("destinataire", b64(d.destinataire)).put("nombre", nombre))).objet
            val enveloppes = JSONArray()
            for (r in p.getJSONArray("relais").objets())
                Enveloppe.fermer(octets(r.getString("cle")), d.id, t.numero)?.let { enveloppes.put(JSONObject().put("sim", r.getString("sim")).put("donnees", b64(it))) }
            reussie(client.envoyer("POST", "/v1/messages/${hex(d.id)}/complement", JSONObject().put("enveloppes", enveloppes).put("nombre", nombre)))
        } catch (e: Refus) {
            if (e.raison == "NON_ACTIVE") throw e
            // Plus de réserve : le message reste en attente de son accusé.
        }
        moteur().suivre(t.id, SuiviRelais.CONFIE)
    }

    private fun annoncerResultats() {
        // Un SMS qui n'est pas parti à temps a déjà été confié à quelqu'un d'autre.
        synchronized(verrou) {
            for (t in registre.taches()) if (t.etat == EtatTache.A_ENVOYER && horloge() > t.limite) registre.modifier(t.copy(etat = EtatTache.REFUSEE, numero = ""))
        }
        val faites = registre.taches().filter { it.etat != EtatTache.A_ENVOYER }.take(200)
        if (faites.isEmpty()) return
        reussie(client.envoyer("POST", "/v1/taches", JSONArray(faites.map { JSONObject().put("id", it.id).put("envoye", it.etat == EtatTache.ENVOYEE) })))
        registre.supprimerTaches(faites.map { it.id })
    }

    // ------------------------------------------------------------------ Du serveur vers le téléphone

    /** Attend des nouvelles pendant [attendre] secondes au plus. */
    fun ecouter(attendre: Int) {
        if (!active) return
        val depuis = memoire.lire(DEPUIS)?.toLongOrNull() ?: 0
        val n = try {
            reussie(client.envoyer("GET", "/v1/nouvelles?depuis=$depuis&attendre=$attendre", attente = attendre)).objet
        } catch (e: Refus) {
            throw IOException(e)
        }
        joint()
        for (x in n.getJSONArray("suivis").objets()) suivi(x.getString("etat"))?.let { moteur().suivre(octets(x.getString("id")), it) }
        for (x in n.getJSONArray("boite").objets()) {
            val f = x.getJSONArray("fragments")
            repeat(f.length()) { moteur().recevoir("", Transport.UNICODE, octets(f.getString(it))) }
        }
        val taches = n.getJSONArray("taches").objets()
        for (x in taches) recevoirTache(x)
        // Enregistré en dernier : après une coupure, on relit plutôt que d'oublier.
        memoire.ecrire(DEPUIS, n.getLong("heure").toString())
        if (taches.isNotEmpty()) hote.relais()
    }

    /** « Confié » est déjà connu depuis le dépôt : le répéter effacerait une demande de complément. */
    private fun suivi(etat: String) = when (etat) {
        "ENVOYE" -> SuiviRelais.ENVOYE
        "RECU" -> SuiviRelais.RECU
        "EXPIRE" -> SuiviRelais.EXPIRE
        else -> null
    }

    private fun recevoirTache(x: JSONObject) {
        val id = x.getLong("id")
        synchronized(vues) {
            if (!vues.add(id)) return
            if (vues.size > 500) vues.remove(vues.first())
        }
        val numero = x.texteOuNul("destinataire")?.let { d -> octets(d).let { cle -> hote.contacts().firstOrNull { cle.contentEquals(it.clePublique) }?.numero } }
            ?: x.texteOuNul("enveloppe")?.let { Enveloppe.ouvrir(cles, octets(x.getString("message")), octets(it)) }
        val sms = octets(x.getString("sms"))
        // Un numéro surtaxé ou étranger coûterait cher à la personne qui aide.
        val valable = numero != null && NUMEROS.matches(numero) && Trame.lire(sms)?.type == TypeTrame.RELAIS
        val t = TacheRelais(id, x.getString("sim"), if (valable) numero!! else "", sms, x.getLong("limite") - client.decalage, if (valable) EtatTache.A_ENVOYER else EtatTache.REFUSEE)
        registre.ajouter(t)
    }

    /** Relit la sanction éventuelle. */
    fun lireEtat() {
        val r = reussie(client.envoyer("GET", "/v1/moi")).objet
        val s = if (r.isNull("sanction")) null else r.getJSONObject("sanction").toString()
        val l = r.getJSONObject("limites")
        val nouveau = mapOf(
            SANCTION to s, REPONSE to r.texteOuNul("reponse"),
            LIMITES to listOf("parJour", "parHeure", "totalParJour", "destinatairesParJour").joinToString(",") { l.getInt(it).toString() },
        )
        if (nouveau.all { (n, v) -> memoire.lire(n) == v }) return
        for ((n, v) in nouveau) memoire.ecrire(n, v)
        hote.nouvelEtat()
    }

    private fun lireSanction(o: JSONObject) = Sanction(
        o.getLong("id"), o.getString("type"), o.getString("raison"), if (o.isNull("fin")) null else o.getLong("fin") - client.decalage, o.getBoolean("contestee"), o.texteOuNul("reponse"),
    )

    // ------------------------------------------------------------------ Aider

    /** Le prochain SMS à envoyer pour quelqu'un, si les limites de ce téléphone le permettent. */
    fun prochainRelais(): SmsSortant? = synchronized(verrou) { chercherRelais() }

    private fun chercherRelais(): SmsSortant? {
        while (true) {
            val t = registre.taches().firstOrNull { it.etat == EtatTache.A_ENVOYER } ?: return null
            val carte = hote.carte()
            val permis = active && aide != Aide.NON && carte != null && sim(carte) == t.sim && horloge() <= t.limite && Entraide.capacite(compteurs(t.sim, t.numero), l = limites) > 0
            if (permis) {
                val transport = if (t.sms.size <= TAILLE_ENTETE + Marquage.TAILLE + Marquage.UTILE_REDUIT) Transport.SIMPLE else Transport.UNICODE
                return SmsSortant.relaye(t.numero, transport, t.sms, t.id)
            }
            registre.modifier(t.copy(etat = EtatTache.REFUSEE, numero = ""))
            hote.aPousser()
        }
    }

    fun resultatRelais(sms: SmsSortant, issue: Issue) {
        if (issue == Issue.PAS_DE_RESEAU) return
        val envoye = issue == Issue.ENVOYE
        synchronized(verrou) {
            val t = registre.taches().firstOrNull { it.id == sms.relais } ?: return
            if (envoye) registre.noter(Envoi(horloge(), t.sim, anonyme(sms.numero)))
            // Même en retard, un SMS parti compte.
            registre.modifier(t.copy(etat = if (envoye) EtatTache.ENVOYEE else EtatTache.REFUSEE, numero = ""))
        }
        refusDeSuite = if (envoye) 0 else refusDeSuite + 1
        if (refusDeSuite >= 3) {
            // Sans doute plus de crédit : inutile de faire attendre les autres.
            refusDeSuite = 0
            pause = horloge() + HEURE
        }
        hote.nouvelEtat()
        hote.aPousser()
    }

    /** Compte les SMS personnels : ils entrent dans le total de la journée. */
    fun noterPersonnel(nombre: Int) {
        if (!active) return
        val sim = hote.carte()?.let { sim(it) } ?: return
        repeat(nombre) { registre.noter(Envoi(horloge(), sim, null)) }
    }

    fun compteurs(sim: String, numero: String? = null): Entraide.Compteurs {
        val maintenant = horloge()
        val jour = debutDuJour()
        val envois = registre.envois(minOf(jour, maintenant - HEURE)).filter { it.sim == sim }
        val duJour = envois.filter { it.date >= jour }
        val aides = duJour.mapNotNull { it.aide }
        return Entraide.Compteurs(
            limite = limite, relayesJour = aides.size, relayesHeure = envois.count { it.aide != null && it.date > maintenant - HEURE },
            personnelsJour = duJour.size - aides.size, destinatairesJour = aides.distinct().size, dejaAide = numero != null && anonyme(numero) in aides,
        )
    }

    fun compteursDuJour() = hote.carte()?.let { compteurs(sim(it)) } ?: Entraide.Compteurs(limite)

    /** SMS offerts chaque jour, du plus récent au plus ancien : aujourd'hui en premier. */
    fun offerts(jours: Int): List<Pair<Long, Int>> {
        val debut = Calendar.getInstance().apply { timeInMillis = debutDuJour() }
        val dates = List(jours) { debut.timeInMillis.also { debut.add(Calendar.DAY_OF_MONTH, -1) } }
        val envois = registre.envois(dates.last()).filter { it.aide != null }
        return dates.mapIndexed { i, d -> d to envois.count { it.date >= d && (i == 0 || it.date < dates[i - 1]) } }
    }

    private fun anonyme(numero: String) = hex(hmac(cles.privee, numero.toByteArray()).copyOf(8))

    private fun sim(c: CarteSim): String {
        val nom = "sim ${c.cle}"
        return memoire.lire(nom) ?: UUID.randomUUID().toString().also { memoire.ecrire(nom, it) }
    }

    private fun debutDuJour() = Calendar.getInstance().run {
        timeInMillis = horloge()
        for (c in listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(c, 0)
        timeInMillis
    }

    // ------------------------------------------------------------------ Signaler

    /** [preuve] est jointe si la personne l'accepte. */
    fun signaler(contact: ByteArray, motif: String, preuve: Preuve?) {
        val o = JSONObject().put("contact", b64(contact)).put("motif", motif)
        preuve?.let { o.put("message", b64(it.idDepot)).put("copie", b64(it.contenu)).put("cle", b64(it.cle)) }
        reussie(client.envoyer("POST", "/v1/signalements", o))
    }

    fun contester(id: Long, texte: String) {
        reussie(client.envoyer("POST", "/v1/sanctions/$id/contestation", JSONObject().put("texte", texte)))
        lireEtat()
    }

    companion object {
        private const val HEURE = 60 * Moteur.MINUTE
        private const val CONNECTE = 75 * Moteur.SECONDE
        private val CODE = Regex("^SewaSMS vérifie ce numéro : (\\d{6})\\.")
        private val NUMEROS = Regex("\\+237[26]\\d{8}")
        private const val NUMERO = "numero"
        private const val DEMANDE = "demande"
        private const val AIDE = "aide"
        private const val LIMITE = "limite"
        private const val SANCTION = "sanction"
        private const val REPONSE = "reponse"
        private const val LIMITES = "limites"
        private const val FAMILLE = "famille"
        private const val EMPREINTE = "empreinte"
        private const val DATE_FAMILLE = "date_famille"
        private const val RETIRES = "retires"
        private const val RECUS = "recus"
        private const val ANNULES = "annules"
        private const val DEPUIS = "depuis"
        private const val JETON = "jeton"
        private const val JETON_DIT = "jeton_dit"

        private fun octetsHex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
