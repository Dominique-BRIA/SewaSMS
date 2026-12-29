package sewachat.protocole

import java.nio.ByteBuffer
import kotlin.random.Random

/**
 * Le cœur de SewaChat : décide quoi envoyer, quoi redemander et quoi afficher.
 * Il ne connaît ni Android ni l'heure : tout passe par [s], [horloge] et [evenements].
 */
class Moteur(
    private val s: Stockage,
    private val cles: Cles,
    private val horloge: () -> Long,
    private val evenements: Evenements = object : Evenements {},
) {
    private val liens = HashMap<String, Pair<ByteArray, Lien?>>()

    // ------------------------------------------------------------------ Contacts

    /** Prépare une conversation. Rien n'est envoyé avant le premier message. */
    fun ouvrir(numero: String, nom: String) = agir {
        if (s.contact(numero) == null) s.enregistrer(Contact(numero, nom, EtatContact.NOUVEAU))
    }

    /** Relance l'échange des clés, ou accepte la nouvelle clé d'un contact vérifié. */
    fun relier(numero: String) = agir {
        val c = s.contact(numero) ?: return@agir
        val cle = c.cleEnAttente
        if (cle != null) {
            lierEtRepondre(c, cle, c.compteurEnAttente, c.transport)
            expedierEnAttente(numero)
        } else if (!c.peutEcrire) envoyerPremiereCle(c, if (c.clePublique == null) Transport.BINAIRE else c.transport)
    }

    private fun envoyerPremiereCle(c: Contact, t: Transport) {
        s.enregistrer(c.copy(etat = EtatContact.ATTENTE, nbCles = 1, dateCle = 0, transport = t, cleEnAttente = null))
        envoyerCle(c, t, 0)
    }

    /** Adopte la clé reçue, renvoie la nôtre et envoie les messages qui attendaient. */
    private fun lierEtRepondre(c: Contact, cle: ByteArray, compteur: Long, transport: Transport) {
        val n = lierSansRepondre(c, cle, compteur, transport)
        envoyerCle(n, transport, 1)
    }

    private fun lierSansRepondre(c: Contact, cle: ByteArray, compteur: Long, transport: Transport): Contact {
        val connue = cle.contentEquals(c.clePublique)
        val etat = if (connue && c.peutEcrire) c.etat else EtatContact.NON_VERIFIE
        if (!connue) oublierTransferts(c)
        val n = c.copy(
            etat = etat, clePublique = cle, cleEnAttente = null, dateLiaison = horloge(), transport = transport,
            compteurReception = if (connue) c.compteurReception else compteur, moitieCode = if (connue) c.moitieCode else null,
        )
        s.enregistrer(n)
        return n
    }

    /** Les envois en cours étaient chiffrés pour l'ancienne clé : leurs messages repartiront avec la nouvelle. */
    private fun oublierTransferts(c: Contact) {
        for (t in s.transfertsDuContact(c.numero)) {
            if (t.actif && t.sortant && !t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.ATTENTE) }
            s.effacerFragments(t.id)
        }
        s.supprimerTransferts(c.numero)
    }

    private fun enAttenteDeLiaison(numero: String) = s.messages(numero).filter { !it.recu && it.etat == EtatMessage.ATTENTE && s.transfertsDuMessage(it.id).isEmpty() }

    /** Les messages écrits avant que les téléphones soient reliés. */
    private fun expedierEnAttente(numero: String) {
        val c = s.contact(numero)?.takeIf { it.pret } ?: return
        for (m in enAttenteDeLiaison(numero)) expedierMessage(c, m)
    }

    private val Contact.pret get() = peutEcrire && !cleChangee

    fun verifier(numero: String, identiques: Boolean) = agir {
        val c = s.contact(numero) ?: return@agir
        if (c.peutEcrire) s.enregistrer(c.copy(etat = if (identiques) EtatContact.VERIFIE else EtatContact.SUSPENDU))
    }

    fun definirMoitie(numero: String, cle: ByteArray, moitie: String) = agir {
        val c = s.contact(numero) ?: return@agir
        if (cle.contentEquals(c.clePublique)) s.enregistrer(c.copy(moitieCode = moitie))
    }

    fun choisirTransport(numero: String, t: Transport, tauxPerte: Double? = null) = agir {
        val c = s.contact(numero) ?: return@agir
        s.enregistrer(c.copy(transport = t, tauxPerte = tauxPerte?.coerceIn(0.01, 0.3) ?: c.tauxPerte))
    }

    fun renommer(numero: String, nom: String) = agir {
        s.contact(numero)?.let { if (it.nom != nom) s.enregistrer(it.copy(nom = nom)) }
    }

    /** Efface les messages. Le contact et ses compteurs restent : un compteur ne doit jamais resservir. */
    fun supprimerConversation(numero: String) = agir {
        for (t in s.transfertsDuContact(numero)) {
            if (t.actif && t.sortant) abandonner(t)
            else if (t.actif) s.modifier(t.copy(etat = EtatTransfert.ANNULE))
            s.effacerFragments(t.id)
        }
        s.supprimerMessages(numero)
    }

    fun marquerLus(numero: String) = agir(signaler = false) {
        val nonLus = s.messages(numero).filter { !it.lu }
        nonLus.forEach { s.modifier(it.copy(lu = true)) }
        if (nonLus.isNotEmpty()) evenements.change()
    }

    private fun envoyerCle(c: Contact, t: Transport, rang: Int) =
        s.ajouter(Controle(numero = c.numero, transport = t, octets = Trame(TypeTrame.KEY, 0, rang, 0, cles.publique + quatre(c.compteurEnvoi)).octets()))

    private fun recevoirCle(numero: String, transport: Transport, t: Trame, nomInconnu: (String) -> String) {
        val cle = t.donnees.copyOf(32)
        val compteur = lireQuatre(t.donnees, 32)
        if (cle.contentEquals(cles.publique) || Lien.etablir(cles, cle) == null) return
        val c = s.contact(numero) ?: Contact(numero, nomInconnu(numero), EtatContact.NOUVEAU)
        val reponse = t.idx == 1
        val connue = cle.contentEquals(c.clePublique)
        when {
            // Les codes étaient différents, ou un contact vérifié change de clé : l'utilisateur décide.
            c.etat == EtatContact.SUSPENDU || c.etat == EtatContact.VERIFIE && !connue -> {
                val n = c.copy(cleEnAttente = cle, compteurEnAttente = compteur, transport = transport)
                s.enregistrer(n)
                if (!cle.contentEquals(c.cleEnAttente)) evenements.cleChangee(n)
                return
            }
            reponse -> {
                // Une réponse que nous n'avons pas demandée, ou déjà reçue.
                if (c.etat != EtatContact.ATTENTE) return
                lierSansRepondre(c, cle, compteur, transport)
            }
            // Chaque réponse coûte un SMS : une par demi-minute au plus.
            c.peutEcrire && horloge() - c.dateLiaison < 30 * SECONDE -> return
            else -> lierEtRepondre(c, cle, compteur, transport)
        }
        expedierEnAttente(numero)
    }

    /** Un message chiffré vient d'un numéro sans clé connue, par exemple après une réinstallation : on lui envoie la nôtre, une fois. */
    private fun demanderCle(numero: String, transport: Transport, nom: String) {
        val c = s.contact(numero) ?: Contact(numero, nom, EtatContact.NOUVEAU)
        if (c.etat != EtatContact.NOUVEAU) return
        s.enregistrer(c.copy(etat = EtatContact.ATTENTE, nbCles = ESSAIS_CLE, dateCle = 0, transport = transport))
        envoyerCle(c, transport, 0)
    }

    private fun lien(c: Contact): Lien? {
        val cle = c.clePublique ?: return null
        liens[c.numero]?.let { if (it.first.contentEquals(cle)) return it.second }
        return Lien.etablir(cles, cle).also { liens[c.numero] = cle to it }
    }

    // ------------------------------------------------------------------ Messages

    fun nbSmsTexte(c: Contact, texte: String): Int {
        val k = fragmentsTexte(c, texte)
        return k + Parite.optimale(k, c.tauxPerte) + premierContact(c)
    }

    /** Le premier message envoie aussi notre clé : 1 SMS de plus. De même si l'autre téléphone n'a jamais répondu. */
    fun premierContact(c: Contact) = if (aRelier(c)) 1 else 0

    fun sansReponse(c: Contact) =
        c.etat == EtatContact.ATTENTE && (c.dateCle < 0 || c.nbCles >= ESSAIS_CLE && c.dateCle > 0 && horloge() - c.dateCle >= DELAI_CLE)

    private fun aRelier(c: Contact) = c.etat == EtatContact.NOUVEAU || sansReponse(c)

    fun nbSmsImage(c: Contact, mode: Mode) = mode.k + Parite.optimale(mode.k, c.tauxPerte) + premierContact(c)

    private fun fragmentsTexte(c: Contact, texte: String) =
        (texte.toByteArray().size + SURCOUT + c.transport.capacite - 1) / c.transport.capacite

    fun envoyerTexte(numero: String, texte: String): Long? = agir {
        val c = s.contact(numero)?.takeIf { it.peutComposer } ?: return@agir null
        val k = fragmentsTexte(c, texte)
        if (texte.isBlank() || k > Mode.DETAILLEE.k) return@agir null
        val id = s.ajouter(Message(numero = numero, recu = false, genre = Genre.TEXTE, texte = texte, etat = EtatMessage.ATTENTE, date = horloge()))
        expedierOuRelier(c, id)
        id
    }

    /** [octets] : l'image compressée, au plus [budget] octets. */
    fun envoyerImage(numero: String, octets: ByteArray, mode: Mode, modeMax: Mode?): Long? = agir {
        val c = s.contact(numero)?.takeIf { it.peutComposer } ?: return@agir null
        val max = modeMax?.takeIf { mode == Mode.APERCU }
        val id = s.ajouter(
            Message(numero = numero, recu = false, genre = Genre.IMAGE, image = s.ecrireImage(octets), mode = mode, modeMax = max, etat = EtatMessage.ATTENTE, date = horloge()),
        )
        expedierOuRelier(c, id)
        id
    }

    private fun expedierOuRelier(c: Contact, idMessage: Long) {
        if (aRelier(c)) envoyerPremiereCle(c, Transport.BINAIRE)
        else if (c.pret) s.message(idMessage)?.let { expedierMessage(c, it) }
    }

    private fun expedierMessage(c: Contact, m: Message) {
        if (m.genre == Genre.TEXTE) {
            // Avec un mode d'envoi moins dense que prévu, un texte très long peut ne plus tenir.
            val k = fragmentsTexte(c, m.texte)
            if (k > Mode.DETAILLEE.k) etatMessage(m.id, EtatMessage.NON_ENVOYE)
            else expedier(c, m.id, TypeTrame.TXT, FORMAT_TEXTE, m.texte.toByteArray(), k)
            return
        }
        val octets = m.image?.let { s.lireImage(it) } ?: return
        val mode = m.mode ?: return
        // Une image préparée pour un autre transport peut ne plus tenir : un fragment de plus suffit alors.
        val k = maxOf(mode.k, (octets.size + SURCOUT + c.transport.capacite - 1) / c.transport.capacite)
        val format = if (mode == Mode.APERCU) FORMAT_APERCU or ((m.modeMax?.ordinal ?: 0) shl 4) else FORMAT_DIRECTE
        expedier(c, m.id, TypeTrame.IMG, format, octets, k)
    }

    /** Octets disponibles pour une image : B(K) = L K - 19, moins 2 pour rappeler le numéro de l'aperçu. */
    fun budget(c: Contact, mode: Mode, reponse: Boolean = false) = c.transport.capacite * mode.k - SURCOUT - if (reponse) 2 else 0

    private fun expedier(c0: Contact, idMessage: Long, type: TypeTrame, format: Int, contenu: ByteArray, k: Int, reponse: Boolean = false) {
        // Relire le contact : son compteur a pu avancer.
        val c = s.contact(c0.numero) ?: return
        val l = lien(c) ?: return
        val taille = c.transport.capacite
        val clair = ByteArray(taille * k - TAILLE_CODE)
        require(contenu.size + 3 <= clair.size) { "Contenu trop long" }
        clair[0] = format.toByte()
        clair[1] = (contenu.size shr 8).toByte()
        clair[2] = contenu.size.toByte()
        contenu.copyInto(clair, 3)
        val compteur = c.compteurEnvoi
        s.enregistrer(c.copy(compteurEnvoi = compteur + 1))
        s.ajouter(
            Transfert(
                numero = c.numero, idMessage = idMessage, sortant = true, type = type, reponse = reponse, compteur = compteur, k = k, taille = taille,
                transport = c.transport, etat = EtatTransfert.ENVOI, bloc = l.sceller(type, compteur, k, clair),
                objectif = k + Parite.optimale(k, c.tauxPerte), date = horloge(),
            ),
        )
        if (!reponse) s.message(idMessage)?.let { s.modifier(it.copy(compteur = compteur)) }
    }

    /** Reprend un envoi non confirmé, sans doublon chez le destinataire. */
    fun renvoyer(idMessage: Long) = agir {
        val m = s.message(idMessage) ?: return@agir
        val c = s.contact(m.numero)?.takeIf { it.peutComposer } ?: return@agir
        if (m.recu || m.etat !in listOf(EtatMessage.NON_CONFIRME, EtatMessage.NON_ENVOYE)) return@agir
        val t = s.transfertsDuMessage(idMessage).lastOrNull { !it.reponse && it.bloc != null }
        if (c.pret && t != null && t.transport == c.transport) {
            s.modifier(t.copy(etat = EtatTransfert.ENVOI, objectif = t.prochain + t.k + Parite.optimale(t.k, c.tauxPerte), nbRelances = 0, refus = 0))
        } else {
            t?.let { s.modifier(it.copy(etat = EtatTransfert.ANNULE, bloc = null)) }
            expedierOuRelier(c, idMessage)
        }
        etatMessage(idMessage, EtatMessage.ATTENTE)
    }

    fun annuler(idMessage: Long) = agir {
        for (t in s.transfertsDuMessage(idMessage)) if (t.actif && t.sortant) {
            abandonner(t)
            if (!t.reponse) etatMessage(idMessage, EtatMessage.ANNULE)
        }
        // Un message qui attendait la réponse de l'autre téléphone.
        s.message(idMessage)?.let { if (!it.recu && it.etat == EtatMessage.ATTENTE) etatMessage(idMessage, EtatMessage.ANNULE) }
    }

    private fun abandonner(t: Transfert) {
        s.modifier(t.copy(etat = EtatTransfert.ANNULE, bloc = null))
        if (t.prochain > 0) controle(t.numero, t.transport, TypeTrame.END, t.compteur, FIN_ENVOI, 0, ByteArray(0))
    }

    private fun etatMessage(id: Long, e: EtatMessage) {
        val m = s.message(id) ?: return
        if (m.etat != e) s.modifier(m.copy(etat = e))
    }

    // ------------------------------------------------------------------ Version nette

    fun demanderNette(idMessage: Long) = agir {
        val m = s.message(idMessage) ?: return@agir
        val mode = m.modeMax ?: return@agir
        val c = s.contact(m.numero)?.takeIf { it.peutEcrire } ?: return@agir
        if (!m.recu || m.nette == EtatNette.OBTENUE || m.nette == EtatNette.INDISPONIBLE) return@agir
        val n = m.nbDemandes + 1
        s.modifier(m.copy(nette = EtatNette.DEMANDEE, nbDemandes = n, dateDemande = horloge()))
        controle(c.numero, c.transport, TypeTrame.GET, m.compteur, n and 0xFF, 0, byteArrayOf(mode.ordinal.toByte()))
    }

    private fun recevoirDemande(c: Contact, transport: Transport, t: Transfert, rang: Int, mode: Mode?) {
        val m = t.idMessage?.let { s.message(it) }
        if (m != null && t.etat != EtatTransfert.TERMINE) {
            s.modifier(t.copy(etat = EtatTransfert.TERMINE, bloc = null))
            etatMessage(m.id, EtatMessage.RECU)
        }
        if (rang <= t.derniereRequete) return
        s.transfert(t.id)?.let { s.modifier(it.copy(derniereRequete = rang)) }
        val permise = m != null && mode != null && m.modeMax != null && mode <= m.modeMax && horloge() - m.date < 7 * JOUR
        if (!permise) {
            controle(c.numero, transport, TypeTrame.END, t.compteur, FIN_NETTE, 0, ByteArray(0))
            return
        }
        if (s.transfertsDuMessage(m!!.id).any { it.reponse && it.actif }) return
        s.ajouter(
            Transfert(
                numero = c.numero, idMessage = m.id, sortant = true, type = TypeTrame.IMG, reponse = true, compteur = -1, k = mode!!.k,
                taille = c.transport.capacite, transport = c.transport, etat = EtatTransfert.A_PREPARER, date = horloge(),
            ),
        )
    }

    /** Version nette à encoder : l'application appelle ensuite [fournirNette]. */
    fun nettePreparable(): Transfert? = lire { s.transfertsActifs().firstOrNull { it.etat == EtatTransfert.A_PREPARER } }

    /** [octets] null : la photo d'origine n'existe plus. */
    fun fournirNette(idTransfert: Long, octets: ByteArray?) = agir {
        val t = s.transfert(idTransfert)?.takeIf { it.etat == EtatTransfert.A_PREPARER } ?: return@agir
        s.modifier(t.copy(etat = EtatTransfert.ANNULE))
        val m = t.idMessage?.let { s.message(it) } ?: return@agir
        val c = s.contact(t.numero)?.takeIf { it.peutEcrire } ?: return@agir
        if (octets == null || octets.size > budget(c, Mode.parK(t.k)!!, true)) {
            controle(c.numero, c.transport, TypeTrame.END, m.compteur, FIN_NETTE, 0, ByteArray(0))
        } else {
            expedier(c, m.id, TypeTrame.IMG, FORMAT_REPONSE, byteArrayOf((m.compteur shr 8).toByte(), m.compteur.toByte()) + octets, t.k, reponse = true)
        }
    }

    // ------------------------------------------------------------------ Réception

    fun recevoir(numero: String, transport: Transport, octets: ByteArray, nomInconnu: (String) -> String = { it }) = agir {
        val t = Trame.lire(octets) ?: return@agir
        if (t.type == TypeTrame.KEY) return@agir recevoirCle(numero, transport, t, nomInconnu)
        val c = s.contact(numero)?.takeIf { it.peutEcrire }
            ?: return@agir if (t.type == TypeTrame.TXT || t.type == TypeTrame.IMG) demanderCle(numero, transport, nomInconnu(numero)) else Unit
        val l = lien(c) ?: return@agir
        when (t.type) {
            TypeTrame.TXT, TypeTrame.IMG -> recevoirFragment(c, l, transport, t)
            TypeTrame.TEST -> recevoirTest(c, l, transport, t)
            TypeTrame.BILAN -> recevoirBilan(c, l, t)
            else -> {
                // END parle d'un transfert de l'autre téléphone, les autres trames d'un transfert parti d'ici.
                val compteur = completer(t.tid, if (t.type == TypeTrame.END) c.compteurReception else c.compteurEnvoi)
                val d = l.verifier(t.type, compteur, t.idx, t.k, t.donnees) ?: return@agir
                if (t.type == TypeTrame.END) recevoirFin(c, compteur, t.idx)
                else {
                    val tr = s.transfert(numero, true, compteur) ?: return@agir
                    when (t.type) {
                        TypeTrame.GET -> recevoirDemande(c, transport, tr, t.idx, Mode.entries.getOrNull(d[0].toInt()))
                        TypeTrame.REQ -> recevoirRequete(tr, t.idx, d[0].toInt() and 0xFF)
                        else -> recevoirAccuse(c, tr, d[0].toInt() and 0xFF, d[1].toInt() and 0xFF)
                    }
                }
            }
        }
    }

    private fun recevoirFragment(c: Contact, l: Lien, transport: Transport, f: Trame) {
        if (f.k == 0 || f.idx >= ReedSolomon.INDICES || f.donnees.size !in 1..Transport.BINAIRE.capacite) return
        val maintenant = horloge()
        val compteur = completer(f.tid, c.compteurReception)
        val t = s.transfert(c.numero, false, compteur) ?: Transfert(
            numero = c.numero, sortant = false, type = f.type, compteur = compteur, k = f.k, taille = f.donnees.size,
            transport = transport, etat = EtatTransfert.RECEPTION, date = maintenant,
        ).let { it.copy(id = s.ajouter(it)) }
        if (t.etat == EtatTransfert.TERMINE) {
            // L'accusé s'est sans doute perdu.
            if (maintenant - t.derniereActivite > 20 * SECONDE) {
                s.modifier(t.copy(derniereActivite = maintenant))
                accuser(t, transport)
            }
            return
        }
        if (t.etat != EtatTransfert.RECEPTION || t.k != f.k || t.taille != f.donnees.size || t.type != f.type) return
        if (!s.ajouterFragment(t.id, f.idx, f.donnees)) return
        val n = t.copy(
            recus = t.recus + 1, rangMax = maxOf(t.rangMax, f.idx + 1), transport = transport, derniereActivite = maintenant,
            echeance = maintenant + silence(t, maintenant), nbRelances = if (t.nbRelances >= RELANCES) RELANCES - 1 else t.nbRelances,
        )
        s.modifier(n)
        if (n.recus < n.k) return
        val clair = ReedSolomon.reconstruire(s.fragments(n.id), n.k)?.let { l.ouvrir(n.type, compteur, n.k, it) }
        s.effacerFragments(n.id)
        if (clair == null) {
            // Un faux fragment s'est glissé dans le lot : on repart de zéro.
            s.modifier(n.copy(recus = 0))
            return
        }
        s.modifier(n.copy(etat = EtatTransfert.TERMINE))
        if (compteur >= c.compteurReception) s.enregistrer(s.contact(c.numero)!!.copy(compteurReception = compteur + 1))
        accuser(n, transport)
        livrer(c, n, clair)
    }

    private fun livrer(c: Contact, t: Transfert, clair: ByteArray) {
        val format = clair[0].toInt() and 0xFF
        val taille = ((clair[1].toInt() and 0xFF) shl 8) or (clair[2].toInt() and 0xFF)
        if (3 + taille > clair.size) return
        val contenu = clair.copyOfRange(3, 3 + taille)
        val base = Message(numero = c.numero, recu = true, genre = Genre.IMAGE, etat = EtatMessage.ARRIVE, compteur = t.compteur, date = horloge(), lu = false)
        val mode = Mode.entries.lastOrNull { it.k <= t.k } ?: Mode.APERCU
        val m = when (format and 0x0F) {
            FORMAT_TEXTE -> base.copy(genre = Genre.TEXTE, texte = String(contenu))
            FORMAT_APERCU -> base.copy(image = s.ecrireImage(contenu), mode = Mode.APERCU, modeMax = Mode.entries.getOrNull(format shr 4)?.takeIf { it != Mode.APERCU })
            FORMAT_DIRECTE -> base.copy(image = s.ecrireImage(contenu), mode = mode)
            FORMAT_REPONSE -> {
                if (contenu.size < 3) return
                val tid = ((contenu[0].toInt() and 0xFF) shl 8) or (contenu[1].toInt() and 0xFF)
                val image = s.ecrireImage(contenu.copyOfRange(2, contenu.size))
                val apercu = s.messages(c.numero).lastOrNull { it.recu && it.genre == Genre.IMAGE && it.mode == Mode.APERCU && (it.compteur and 0xFFFF).toInt() == tid }
                if (apercu != null) {
                    val n = apercu.copy(image = image, mode = mode, nette = EtatNette.OBTENUE)
                    s.modifier(n)
                    evenements.messageRecu(c, n)
                    return
                }
                base.copy(image = image, mode = mode)
            }
            else -> return
        }
        evenements.messageRecu(c, m.copy(id = s.ajouter(m)))
    }

    private fun recevoirRequete(t: Transfert, rang: Int, manque: Int) {
        if (rang <= t.derniereRequete || t.bloc == null || manque !in 1..t.k) return
        if (t.etat != EtatTransfert.ATTENTE && t.etat != EtatTransfert.NON_CONFIRME) return
        if (horloge() - t.date > 7 * JOUR) return
        s.modifier(t.copy(derniereRequete = rang, etat = EtatTransfert.ENVOI, objectif = t.prochain + manque + 1, nbRelances = 0))
        if (!t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.EN_COURS) }
    }

    private fun recevoirAccuse(c: Contact, t: Transfert, recus: Int, rangMax: Int) {
        if (t.etat == EtatTransfert.TERMINE || t.etat == EtatTransfert.ANNULE) return
        s.modifier(t.copy(etat = EtatTransfert.TERMINE, bloc = null))
        if (!t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.RECU) }
        if (rangMax >= 8 && recus in 1..rangMax && t.prochain <= ReedSolomon.INDICES) {
            val p = 1 - recus.toDouble() / rangMax
            val n = s.contact(c.numero) ?: return
            s.enregistrer(n.copy(tauxPerte = (0.8 * n.tauxPerte + 0.2 * p).coerceIn(0.01, 0.3)))
        }
    }

    private fun recevoirFin(c: Contact, compteur: Long, motif: Int) {
        val t = s.transfert(c.numero, false, compteur) ?: return
        if (motif == FIN_NETTE) {
            s.messages(c.numero).lastOrNull { it.recu && it.compteur == compteur && it.nette == EtatNette.DEMANDEE }
                ?.let { s.modifier(it.copy(nette = EtatNette.INDISPONIBLE)) }
            return
        }
        if (t.etat != EtatTransfert.RECEPTION) return
        s.modifier(t.copy(etat = EtatTransfert.ANNULE))
        s.effacerFragments(t.id)
        s.messages(c.numero).lastOrNull { it.nette == EtatNette.DEMANDEE }?.let { s.modifier(it.copy(nette = EtatNette.AUCUNE)) }
    }

    private fun accuser(t: Transfert, transport: Transport) =
        controle(t.numero, transport, TypeTrame.ACK, t.compteur, 0, 0, byteArrayOf(t.recus.toByte(), t.rangMax.toByte()))

    private fun controle(numero: String, transport: Transport, type: TypeTrame, compteur: Long, idx: Int, k: Int, d: ByteArray) {
        val l = s.contact(numero)?.let { lien(it) } ?: return
        s.ajouter(Controle(numero = numero, transport = transport, octets = Trame(type, (compteur and 0xFFFF).toInt(), idx, k, l.signer(type, compteur, idx, k, d)).octets()))
    }

    /** Durée de silence après laquelle on redemande des fragments : 5 tau, 15 s au minimum, doublée à chaque relance. */
    private fun silence(t: Transfert, maintenant: Long): Long {
        val tau = if (t.recus > 0) (maintenant - t.date) / t.recus else 0
        return maxOf(15 * SECONDE, minOf(5 * tau, 2 * MINUTE)) shl minOf(t.nbRelances, RELANCES)
    }

    // ------------------------------------------------------------------ Mesure de la liaison

    fun mesurer(numero: String, parMode: Int): Long? = agir {
        val c = s.contact(numero)?.takeIf { it.peutEcrire } ?: return@agir null
        if (parMode !in 1..200 || s.mesures().any { it.sortant && it.active }) return@agir null
        s.ajouter(Mesure(numero = c.numero, sortant = true, tid = Random.nextInt(1, 65536), parMode = parMode, etat = EtatMesure.ENVOI, date = horloge()))
    }

    fun annulerMesure(id: Long) = agir {
        s.mesures().firstOrNull { it.id == id && it.active }?.let { s.modifier(it.copy(etat = EtatMesure.ANNULEE)) }
    }

    private fun smsMesure(m: Mesure): SmsSortant? {
        val l = s.contact(m.numero)?.let { lien(it) } ?: return null
        val t = Transport.entries[m.prochain / m.parMode]
        val rang = m.prochain % m.parMode
        val d = ByteBuffer.allocate(t.capacite - TAILLE_CODE)
        d.put(t.ordinal.toByte()).putLong(horloge())
        // Le reste du SMS est rempli pour mesurer un vrai SMS plein, avec toutes les valeurs d'octets.
        while (d.hasRemaining()) d.put((d.position() * 37 + rang * 11).toByte())
        return SmsSortant(m.numero, t, Trame(TypeTrame.TEST, m.tid, rang, m.parMode, l.signer(TypeTrame.TEST, m.tid.toLong(), rang, m.parMode, d.array())).octets(), mesure = m.id)
    }

    private fun recevoirTest(c: Contact, l: Lien, transport: Transport, f: Trame) {
        if (f.k == 0 || f.idx >= f.k || f.donnees.size < 9 + TAILLE_CODE) return
        val maintenant = horloge()
        val intact = l.verifier(TypeTrame.TEST, f.tid.toLong(), f.idx, f.k, f.donnees) != null
        val m = s.mesures().firstOrNull { !it.sortant && it.numero == c.numero && it.tid == f.tid && it.parMode == f.k }
            ?: if (!intact) return else Mesure(numero = c.numero, sortant = false, tid = f.tid, parMode = f.k, etat = EtatMesure.RECEPTION, date = maintenant)
                .let { it.copy(id = s.ajouter(it)) }
        if (m.etat != EtatMesure.RECEPTION) return
        if (!s.ajouterReleve(m.id, Releve(transport, f.idx, ByteBuffer.wrap(f.donnees, 1, 8).long, maintenant, intact))) return
        // Un transport entièrement bloqué laisse un long silence au milieu du test.
        s.modifier(m.copy(prochain = m.prochain + 1, echeance = maintenant + maxOf(90 * SECONDE, m.parMode * 6 * SECONDE + MINUTE)))
    }

    private fun conclureMesure(m: Mesure) {
        val b = Bilan.calculer(m.parMode, s.releves(m.id))
        s.modifier(m.copy(etat = EtatMesure.TERMINEE, bilan = b))
        // Le bilan repart par chaque transport qui fonctionne : le retour peut être bloqué sur l'un d'eux.
        for (t in Transport.entries) if (b.lignes[t.ordinal].intacts > 0) controle(m.numero, t, TypeTrame.BILAN, m.tid.toLong(), 0, 0, b.octets())
    }

    private fun recevoirBilan(c: Contact, l: Lien, t: Trame) {
        val b = Bilan.lire(l.verifier(TypeTrame.BILAN, t.tid.toLong(), t.idx, t.k, t.donnees) ?: return) ?: return
        val m = s.mesures().firstOrNull { it.sortant && it.numero == c.numero && it.tid == t.tid && it.bilan == null } ?: return
        s.modifier(m.copy(etat = EtatMesure.TERMINEE, bilan = b))
    }

    // ------------------------------------------------------------------ File d'envoi

    /** Le prochain SMS à envoyer : d'abord les réponses, puis les textes, les photos et enfin les mesures. */
    fun prochainSms(): SmsSortant? = lire {
        s.controles().minByOrNull { it.id }?.let { return@lire SmsSortant(it.numero, it.transport, it.octets, controle = it.id) }
        s.transfertsActifs().filter { it.etat == EtatTransfert.ENVOI && it.bloc != null }
            .minWithOrNull(compareBy({ it.type != TypeTrame.TXT }, { it.id }))?.let { t ->
                val idx = if (t.prochain < ReedSolomon.INDICES) t.prochain else (t.prochain - ReedSolomon.INDICES) % t.k
                val f = Trame(t.type, (t.compteur and 0xFFFF).toInt(), idx, t.k, ReedSolomon.fragment(t.bloc!!, t.k, idx))
                return@lire SmsSortant(t.numero, t.transport, f.octets(), transfert = t.id)
            }
        s.mesures().firstOrNull { it.sortant && it.etat == EtatMesure.ENVOI }?.let { smsMesure(it) }
    }

    fun resultat(sms: SmsSortant, issue: Issue, duree: Long = 0) = agir {
        if (issue == Issue.PAS_DE_RESEAU) return@agir
        val maintenant = horloge()
        val envoye = issue == Issue.ENVOYE
        sms.controle?.let { id ->
            val c = s.controles().firstOrNull { it.id == id } ?: return@let
            if (!envoye && c.refus + 1 < REFUS) return@let s.modifier(c.copy(refus = c.refus + 1))
            s.supprimerControle(id)
            if (Trame.lire(c.octets)?.type == TypeTrame.KEY) {
                val contact = s.contact(c.numero)
                if (contact?.etat == EtatContact.ATTENTE) s.enregistrer(contact.copy(dateCle = if (envoye) maintenant else -1))
            }
        }
        sms.transfert?.let { id ->
            // L'accusé ou une annulation a pu arriver pendant l'envoi.
            val t = s.transfert(id)?.takeIf { it.etat == EtatTransfert.ENVOI } ?: return@let
            if (!envoye) {
                val fini = t.refus + 1 >= REFUS
                s.modifier(t.copy(refus = t.refus + 1, etat = if (fini) EtatTransfert.ECHEC else t.etat))
                if (fini && !t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.NON_ENVOYE) }
                return@let
            }
            val fini = t.prochain + 1 >= t.objectif
            s.modifier(
                t.copy(
                    prochain = t.prochain + 1, refus = 0, etat = if (fini) EtatTransfert.ATTENTE else t.etat, derniereActivite = maintenant,
                    echeance = maintenant + if (t.nbRelances == 0) MINUTE else 2 * MINUTE,
                ),
            )
            if (!t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.EN_COURS) }
        }
        sms.mesure?.let { id ->
            val m = s.mesures().firstOrNull { it.id == id && it.etat == EtatMesure.ENVOI } ?: return@let
            if (!envoye) return@let s.modifier(m.copy(refus = m.refus + 1, etat = if (m.refus + 1 >= REFUS) EtatMesure.ECHEC else m.etat))
            val fini = m.prochain + 1 >= m.total
            s.modifier(
                m.copy(
                    prochain = m.prochain + 1, refus = 0, dureeEnvoi = m.dureeEnvoi + duree, etat = if (fini) EtatMesure.ATTENTE else m.etat,
                    echeance = maintenant + 5 * MINUTE + maxOf(90 * SECONDE, m.parMode * 6 * SECONDE + MINUTE),
                ),
            )
        }
    }

    // ------------------------------------------------------------------ Délais

    /** Traite les délais écoulés et rend la date du prochain, ou null si plus rien n'est attendu. */
    fun echeances(): Long? {
        val maintenant = horloge()
        var change = false
        val prochaine = lire {
            for (t in s.transfertsActifs()) when (t.etat) {
                EtatTransfert.ATTENTE -> if (maintenant >= t.echeance) {
                    change = true
                    if (t.nbRelances == 0) s.modifier(t.copy(etat = EtatTransfert.ENVOI, objectif = t.prochain + 1, nbRelances = 1))
                    else {
                        s.modifier(t.copy(etat = EtatTransfert.NON_CONFIRME))
                        if (!t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.NON_CONFIRME) }
                    }
                }
                EtatTransfert.RECEPTION -> if (maintenant - t.derniereActivite > JOUR) {
                    change = true
                    s.modifier(t.copy(etat = EtatTransfert.ANNULE))
                    s.effacerFragments(t.id)
                } else if (t.nbRelances < RELANCES && maintenant >= t.echeance && t.recus in 1 until t.k) {
                    change = true
                    val n = t.nbRelances + 1
                    s.modifier(t.copy(nbRelances = n, derniereRequete = t.derniereRequete + 1, echeance = maintenant + silence(t.copy(nbRelances = n), t.derniereActivite)))
                    controle(t.numero, t.transport, TypeTrame.REQ, t.compteur, t.derniereRequete + 1, 0, byteArrayOf((t.k - t.recus).toByte()))
                }
                else -> {}
            }
            for (m in s.mesures()) if (m.active && m.etat != EtatMesure.ENVOI && maintenant >= m.echeance) {
                change = true
                if (m.sortant) s.modifier(m.copy(etat = EtatMesure.SANS_REPONSE)) else conclureMesure(m)
            }
            // Sans réponse, notre clé repart par le mode d'envoi suivant, tant qu'un message attend.
            val attendus = s.contacts().filter { it.etat == EtatContact.ATTENTE && it.dateCle > 0 && it.nbCles < ESSAIS_CLE && enAttenteDeLiaison(it.numero).isNotEmpty() }
            for (c in attendus) if (maintenant >= c.dateCle + DELAI_CLE) {
                change = true
                val t = Transport.entries[(c.transport.ordinal + 1) % Transport.entries.size]
                s.enregistrer(c.copy(nbCles = c.nbCles + 1, dateCle = 0, transport = t))
                envoyerCle(c, t, 0)
            }
            val dates = attendus.map { it.dateCle + DELAI_CLE }.filter { it > maintenant } +
                s.transfertsActifs().mapNotNull { t ->
                when {
                    t.etat == EtatTransfert.ATTENTE -> t.echeance
                    t.etat == EtatTransfert.RECEPTION && t.recus in 1 until t.k && t.nbRelances < RELANCES -> t.echeance
                    else -> null
                }
            } + s.mesures().filter { it.active && it.etat != EtatMesure.ENVOI }.map { it.echeance }
            dates.minOrNull()
        }
        if (change) evenements.change()
        return prochaine
    }

    // ------------------------------------------------------------------ Outils

    /** Retrouve le compteur complet à partir de ses 16 bits de poids faible, au plus près du compteur attendu. */
    internal fun completer(tid: Int, attendu: Long): Long {
        val base = (attendu and 0xFFFF.inv().toLong()) or tid.toLong()
        return listOf(base - 65536, base, base + 65536).filter { it >= 0 }.minBy { kotlin.math.abs(it - attendu) }
    }

    @Synchronized
    private fun <T> lire(bloc: () -> T): T = s.transaction(bloc)

    private fun <T> agir(signaler: Boolean = true, bloc: () -> T): T {
        val r = lire(bloc)
        if (signaler) evenements.change()
        return r
    }

    companion object {
        /** Format, longueur et authentification. */
        const val SURCOUT = 3 + TAILLE_CODE
        const val SECONDE = 1000L
        const val MINUTE = 60 * SECONDE
        const val JOUR = 24 * 60 * MINUTE
        /** Notre clé part au plus trois fois, une par mode d'envoi. */
        const val ESSAIS_CLE = 3
        private const val DELAI_CLE = 2 * MINUTE
        private const val RELANCES = 3
        private const val REFUS = 3
        private const val FORMAT_TEXTE = 1
        private const val FORMAT_APERCU = 2
        private const val FORMAT_DIRECTE = 3
        private const val FORMAT_REPONSE = 4
        private const val FIN_ENVOI = 0
        private const val FIN_NETTE = 2
    }
}
