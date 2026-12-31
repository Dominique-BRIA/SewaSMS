package sewachat.scenarios

import sewachat.protocole.*
import kotlin.random.Random

/** Deux téléphones reliés par un réseau simulé qui perd, retarde et mélange les SMS. Le temps est virtuel. */
class Banc(
    creer: (String) -> Stockage,
    var perte: Double = 0.0,
    graine: Int = 1,
    private val delaiMax: Long = 4000,
) {
    private val hasard = Random(graine)
    var heure = 1_800_000_000_000L
    var bloques: Set<Transport> = emptySet()
    var saboter: ((ByteArray) -> ByteArray)? = null

    /** La clé publique du serveur d'entraide, ou null si les téléphones n'en ont pas. */
    var serveur: ByteArray? = null

    inner class Telephone(val numero: String, s: Stockage) {
        var s = s
            private set
        lateinit var cles: Cles
            private set

        /** Les numéros du répertoire. */
        val repertoire = HashSet<String>()
        val relaisAnnules = ArrayList<ByteArray>()
        val relaisRecus = ArrayList<ByteArray>()
        var enLigne = false
        val clesChangees = ArrayList<Contact>()
        var moteur = demarrer()
            private set

        fun reinstaller(neuf: Stockage) {
            s = neuf
            moteur = demarrer()
        }

        private fun demarrer() = Moteur(s, Cles.nouvelles().also { cles = it }, { heure }, object : Evenements {
            override fun cleChangee(c: Contact) { clesChangees += c }
            override fun relaisAnnule(id: ByteArray) { relaisAnnules += id }
            override fun relaisRecu(id: ByteArray) { relaisRecus += id }
        }, object : Entourage {
            override val serveur get() = this@Banc.serveur
            override fun estProche(numero: String) = numero in repertoire
            override val enLigne get() = this@Telephone.enLigne
            override fun parInternet(numero: String) = this@Telephone.enLigne
        })
        var envoyes = 0
        var libre = 0L
        var issue = Issue.ENVOYE

        /** Faux : ce téléphone n'a que son application SMS. */
        var sewachat = true
        val smsLisibles = ArrayList<String>()
    }

    private class Transit(val vers: Telephone, val de: String, val t: Transport, val octets: ByteArray, val arrivee: Long, val texte: String? = null)

    val a = Telephone("+237699000001", creer("a"))
    val b = Telephone("+237677000002", creer("b"))
    private val enRoute = ArrayList<Transit>()

    /** Laisse passer [secondes] secondes. */
    fun attendre(secondes: Int) = repeat(secondes) {
        heure += 1000
        for (t in enRoute.filter { it.arrivee <= heure }.sortedBy { it.arrivee }) {
            enRoute.remove(t)
            if (t.texte != null) t.vers.smsLisibles += t.texte
            if (!t.vers.sewachat) continue
            if (t.texte != null) t.vers.moteur.recevoirOrdinaire(t.de, t.texte) else t.vers.moteur.recevoir(t.de, t.t, t.octets)
        }
        for ((de, vers) in listOf(a to b, b to a)) {
            de.moteur.echeances()
            if (heure < de.libre) continue
            val sms = de.moteur.prochainSms() ?: continue
            de.libre = heure + 3000
            check(sms.numero == vers.numero)
            sms.texte?.let { texte ->
                de.moteur.resultat(sms, de.issue, 1500)
                if (de.issue == Issue.ENVOYE) {
                    de.envoyes += SmsOrdinaire.nombre(texte)
                    if (hasard.nextDouble() >= perte) enRoute += Transit(vers, de.numero, sms.transport, sms.octets, heure + 1000 + hasard.nextLong(delaiMax), texte)
                }
            }
            if (sms.texte != null) continue
            // Chaque SMS doit tenir dans un seul SMS réel et survivre à son codage.
            val recu = if (sms.transport == Transport.BINAIRE) sms.octets.also { check(it.size <= 133) }
            else {
                val texte = Transport.versTexte(sms.transport, sms.octets)
                check(texte.length <= if (sms.transport == Transport.UNICODE) 70 else 160)
                Transport.depuisTexte(texte)!!.also { check(it.first == sms.transport) }.second
            }
            de.moteur.resultat(sms, de.issue, 1500)
            if (de.issue != Issue.ENVOYE) continue
            de.envoyes++
            if (sms.transport in bloques || hasard.nextDouble() < perte) continue
            enRoute += Transit(vers, de.numero, sms.transport, saboter?.invoke(recu) ?: recu, heure + 1000 + hasard.nextLong(delaiMax))
        }
    }

    /** Relie les deux téléphones sans laisser de message. */
    fun lier() {
        a.moteur.ouvrir(b.numero, "B")
        a.moteur.relier(b.numero)
        attendre(15)
        check(a.s.contact(b.numero)!!.peutEcrire && b.s.contact(a.numero)!!.peutEcrire) { "Téléphones non reliés" }
    }
}
