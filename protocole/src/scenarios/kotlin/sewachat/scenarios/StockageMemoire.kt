package sewachat.scenarios

import sewachat.protocole.*

class StockageMemoire : Stockage {
    private val contacts = LinkedHashMap<String, Contact>()
    private val messages = LinkedHashMap<Long, Message>()
    private val transferts = LinkedHashMap<Long, Transfert>()
    private val fragments = HashMap<Long, HashMap<Int, ByteArray>>()
    private val controles = LinkedHashMap<Long, Controle>()
    private val mesures = LinkedHashMap<Long, Mesure>()
    private val releves = HashMap<Long, ArrayList<Releve>>()
    private val images = HashMap<String, ByteArray>()
    private var suite = 0L

    override fun <T> transaction(bloc: () -> T) = bloc()
    override fun contact(numero: String) = contacts[numero]
    override fun contacts() = contacts.values.toList()
    override fun enregistrer(c: Contact) { contacts[c.numero] = c }
    override fun supprimerContact(numero: String) { contacts.remove(numero) }
    override fun message(id: Long) = messages[id]
    override fun messages(numero: String) = messages.values.filter { it.numero == numero }.sortedWith(compareBy({ it.date }, { it.id }))
    override fun ajouter(m: Message) = (++suite).also { messages[it] = m.copy(id = it) }
    override fun modifier(m: Message) { messages[m.id] = m }
    override fun supprimerMessages(numero: String) { messages.values.removeAll { it.numero == numero } }
    override fun supprimerMessage(id: Long) { messages.remove(id) }
    override fun effacerImage(m: Message) { m.image?.let { images.remove(it) } }
    override fun transfert(id: Long) = transferts[id]
    override fun transfert(numero: String, sortant: Boolean, compteur: Long) =
        transferts.values.firstOrNull { it.numero == numero && it.sortant == sortant && it.compteur == compteur }
    override fun transfertsActifs() = transferts.values.filter { it.actif }
    override fun transfertsDuMessage(idMessage: Long) = transferts.values.filter { it.idMessage == idMessage }
    override fun transfertsDuContact(numero: String) = transferts.values.filter { it.numero == numero }
    override fun ajouter(t: Transfert) = (++suite).also { transferts[it] = t.copy(id = it) }
    override fun modifier(t: Transfert) { transferts[t.id] = t }
    override fun supprimerTransferts(numero: String) { transferts.values.removeAll { it.numero == numero } }
    override fun ajouterFragment(idTransfert: Long, idx: Int, donnees: ByteArray) =
        fragments.getOrPut(idTransfert) { HashMap() }.putIfAbsent(idx, donnees) == null
    override fun fragments(idTransfert: Long): Map<Int, ByteArray> = fragments[idTransfert].orEmpty()
    override fun effacerFragments(idTransfert: Long) { fragments.remove(idTransfert) }
    override fun controles() = controles.values.toList()
    override fun ajouter(c: Controle) { controles[++suite] = c.copy(id = suite) }
    override fun modifier(c: Controle) { controles[c.id] = c }
    override fun supprimerControle(id: Long) { controles.remove(id) }
    override fun mesures() = mesures.values.toList()
    override fun ajouter(m: Mesure) = (++suite).also { mesures[it] = m.copy(id = it) }
    override fun modifier(m: Mesure) { mesures[m.id] = m }
    override fun ajouterReleve(idMesure: Long, r: Releve): Boolean {
        val l = releves.getOrPut(idMesure) { ArrayList() }
        return l.none { it.transport == r.transport && it.rang == r.rang } && l.add(r)
    }
    override fun releves(idMesure: Long): List<Releve> = releves[idMesure].orEmpty()
    override fun ecrireImage(octets: ByteArray) = "image${++suite}".also { images[it] = octets }
    override fun lireImage(nom: String) = images[nom]
}
