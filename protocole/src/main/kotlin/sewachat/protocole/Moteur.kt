package sewachat.protocole

import java.nio.ByteBuffer
import kotlin.random.Random

/**
 * Le cœur de SewaSMS : décide quoi envoyer, quoi redemander et quoi afficher.
 * Il ne connaît ni Android ni l'heure : tout passe par [s], [horloge] et [evenements].
 */
class Moteur(
    private val s: Stockage,
    private val cles: Cles,
    private val horloge: () -> Long,
    private val evenements: Evenements = object : Evenements {},
    private val entourage: Entourage? = null,
) {
    private val liens = HashMap<String, Pair<ByteArray, Lien?>>()

    /** Les numéros dont un message chiffré vient d'arriver sans que nous ayons leur clé. */
    private val illisibles = HashSet<String>()

    // ------------------------------------------------------------------ Contacts

    /** Prépare une conversation. Rien n'est envoyé avant le premier message. */
    fun ouvrir(numero: String, nom: String) = agir {
        if (s.contact(numero) == null) s.enregistrer(Contact(numero, nom, EtatContact.NOUVEAU))
    }

    /** Présente de nouveau ce téléphone à l'autre, ou accepte la nouvelle clé d'un contact vérifié. */
    fun relier(numero: String) = agir {
        val c = s.contact(numero) ?: return@agir
        val cle = c.cleEnAttente
        if (cle != null) {
            lierEtRepondre(c, cle, c.compteurEnAttente, c.transport)
            expedierEnAttente(numero)
        } else if (!c.peutEcrire && c.telephone) presenter(c)
    }

    /** Envoie notre clé. Chaque nouvel essai passe par le mode d'envoi suivant, au cas où l'opérateur en bloque un. */
    private fun presenter(c: Contact) {
        s.enregistrer(c.copy(etat = EtatContact.ATTENTE, nbCles = c.nbCles + 1, dateCle = 0, cleEnAttente = null))
        envoyerCle(c, if (c.clePublique != null) c.transport else Transport.entries[c.nbCles % Transport.entries.size], 0)
    }

    /** L'autre téléphone n'a jamais eu notre réponse, faute de crédit : elle repart avec ce message. */
    private fun rappelerCle(c: Contact) {
        if (!c.peutEcrire || c.dateCle >= 0) return
        s.enregistrer(c.copy(dateCle = 0))
        envoyerCle(c, c.transport, 1)
    }

    /** Adopte la clé reçue, renvoie la nôtre et envoie les messages qui attendaient. */
    private fun lierEtRepondre(c: Contact, cle: ByteArray, compteur: Long, transport: Transport) {
        val n = lierSansRepondre(c, cle, compteur, transport).copy(dateCle = 0)
        s.enregistrer(n)
        envoyerCle(n, transport, 1)
    }

    private fun lierSansRepondre(c: Contact, cle: ByteArray, compteur: Long, transport: Transport): Contact {
        val connue = cle.contentEquals(c.clePublique)
        val etat = if (connue && c.peutEcrire) c.etat else EtatContact.NON_VERIFIE
        if (!connue) oublierTransferts(c)
        val n = c.copy(
            etat = etat, clePublique = cle, cleEnAttente = null, dateCle = horloge(), dateLiaison = horloge(), transport = transport,
            compteurReception = if (connue) c.compteurReception else compteur, moitieCode = if (connue) c.moitieCode else null,
            attestation = if (connue) c.attestation else null, dateAttestation = if (connue) c.dateAttestation else 0,
        )
        s.enregistrer(n)
        illisibles -= c.numero
        return n
    }

    /** Les envois en cours étaient chiffrés pour l'ancienne clé : leurs messages repartiront avec la nouvelle. */
    private fun oublierTransferts(c: Contact) {
        // Sans ancienne clé, rien n'était chiffré : les envois en cours continuent.
        if (c.clePublique == null) return
        for (t in s.transfertsDuContact(c.numero)) {
            if (t.actif && t.sortant && t.type == TypeTrame.RELAIS) t.idMessage?.let { etatMessage(it, EtatMessage.NON_ENVOYE) }
            else if (t.actif && t.sortant && !t.reponse) t.idMessage?.let { etatMessage(it, if (t.clair && t.prochain > 0) EtatMessage.NON_CONFIRME else EtatMessage.ATTENTE) }
            s.effacerFragments(t.id)
        }
        s.supprimerTransferts(c.numero)
    }

    private fun enAttenteDeLiaison(numero: String) = s.messages(numero).filter { !it.recu && it.etat == EtatMessage.ATTENTE && s.transfertsDuMessage(it.id).isEmpty() }

    /** Les messages écrits avant que l'utilisateur accepte la nouvelle clé d'un contact vérifié. */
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
        for (t in s.transfertsDuContact(numero)) if (t.actif) {
            if (t.sortant) arreter(t) else s.modifier(t.copy(etat = EtatTransfert.ANNULE))
            s.effacerFragments(t.id)
        }
        s.supprimerMessages(numero)
    }

    /** Efface un message de ce téléphone seulement. S'il n'était pas entièrement parti, son envoi s'arrête. */
    fun supprimerMessage(id: Long) = agir {
        val m = s.message(id) ?: return@agir
        // Une suppression pour tous continue, même si l'utilisateur efface aussi sa trace ici.
        if (!m.changement.supprime) s.transfertsDuMessage(id).forEach { if (it.sortant) arreter(it) }
        s.supprimerMessage(id)
    }

    /** Un envoi terminé reste disponible : l'autre téléphone peut encore demander un SMS perdu. */
    private fun arreter(t: Transfert) {
        if (t.etat == EtatTransfert.ENVOI || t.etat == EtatTransfert.A_PREPARER || t.type == TypeTrame.RELAIS && t.actif) abandonner(t)
    }

    /** L'autre téléphone doit avoir SewaSMS, et avoir reçu ce message par SewaSMS. */
    fun peutSupprimerPourTous(c: Contact, m: Message) = !m.recu && c.pret && !m.ordinaire &&
        (!m.changement.supprime || m.changement.echec) && m.etat in listOf(EtatMessage.EN_COURS, EtatMessage.RECU, EtatMessage.NON_CONFIRME, EtatMessage.CONFIE, EtatMessage.RELAYE)

    fun nbSmsSuppression(c: Contact) = 1 + Parite.optimale(1, c.tauxPerte) + premierContact(c)

    /** Efface un message sur les deux téléphones. Il reste ici une mention « Message supprimé ». */
    fun supprimerPourTous(id: Long) = agir {
        val m = s.message(id) ?: return@agir
        val c = s.contact(m.numero) ?: return@agir
        if (!peutSupprimerPourTous(c, m)) return@agir
        s.transfertsDuMessage(id).forEach { arreter(it) }
        s.effacerImage(m)
        s.modifier(vide(m).copy(changement = Changement.SUPPR_EN_COURS))
        rappelerCle(c)
        expedier(c, id, TypeTrame.TXT, FORMAT_SUPPRESSION, reference(m), 1, reponse = true)
    }

    private fun vide(m: Message) = m.copy(genre = Genre.TEXTE, texte = "", image = null, mode = null, modeMax = null, nette = EtatNette.AUCUNE, clair = false, duree = 0)

    private fun reference(m: Message) = byteArrayOf((m.compteur shr 8).toByte(), m.compteur.toByte())

    fun peutCorriger(c: Contact, m: Message) =
        !m.recu && m.genre == Genre.TEXTE && !m.changement.supprime && c.peutComposer && !c.cleChangee

    private fun parti(m: Message) = m.etat !in listOf(EtatMessage.ATTENTE, EtatMessage.NON_ENVOYE, EtatMessage.ANNULE)

    /** Vrai si l'autre personne recevra un nouveau message « Correction : », faute de pouvoir changer le premier. */
    fun parCorrection(c: Contact, m: Message) = parti(m) && (!c.peutEcrire || m.ordinaire)

    fun nbSmsCorrection(c: Contact, m: Message, texte: String) = when {
        !parti(m) -> nbSmsTexte(c, texte)
        parCorrection(c, m) -> nbSmsTexte(c, CORRECTION + texte)
        else -> fragments(c, texte.toByteArray().size + 2).let { it + Parite.optimale(it, c.tauxPerte) } + premierContact(c)
    }

    /** Change un texte déjà écrit. S'il n'est pas encore parti, seul le nouveau texte part. */
    fun corriger(id: Long, texte: String) = agir {
        val m = s.message(id) ?: return@agir
        val c = s.contact(m.numero) ?: return@agir
        if (!peutCorriger(c, m) || texte.isBlank() || fragments(c, (CORRECTION + texte).toByteArray().size) > Mode.DETAILLEE.k) return@agir
        if (!parti(m)) {
            s.transfertsDuMessage(id).forEach { arreter(it) }
            s.modifier(m.copy(texte = texte, etat = EtatMessage.ATTENTE))
            envoyer(c, id)
            return@agir
        }
        // Une modification pas encore partie est remplacée par celle-ci.
        s.transfertsDuMessage(id).forEach { if (it.reponse) arreter(it) }
        s.modifier(m.copy(texte = texte, changement = Changement.MODIF_EN_COURS))
        val correction = (CORRECTION + texte).toByteArray()
        if (!c.peutEcrire) {
            if (c.telephone && c.dateCle < 0) presenter(c)
            return@agir expedierOrdinaire(c, id, CORRECTION + texte, reponse = true)
        }
        rappelerCle(c)
        if (m.ordinaire) expedier(c, id, TypeTrame.TXT, FORMAT_TEXTE, correction, fragments(c, correction.size), reponse = true)
        else (reference(m) + texte.toByteArray()).let { expedier(c, id, TypeTrame.TXT, FORMAT_MODIFICATION, it, fragments(c, it.size), reponse = true) }
    }

    private fun suivreChangement(t: Transfert, envoye: Boolean) {
        val m = t.idMessage?.let { s.message(it) } ?: return
        val n = when (m.changement) {
            Changement.MODIF_EN_COURS -> if (envoye) Changement.MODIFIE else Changement.MODIF_ECHEC
            Changement.SUPPR_EN_COURS -> if (envoye) Changement.SUPPRIME else Changement.SUPPR_ECHEC
            else -> return
        }
        s.modifier(m.copy(changement = n))
    }

    fun marquerLus(numero: String) = agir(signaler = false) {
        val nonLus = s.messages(numero).filter { !it.lu }
        nonLus.forEach { s.modifier(it.copy(lu = true)) }
        if (nonLus.isNotEmpty()) evenements.change()
    }

    /** Une réponse part vers une clé connue : elle emporte aussi notre attestation, sans SMS de plus. */
    private fun envoyerCle(c: Contact, t: Transport, rang: Int) {
        val ajout = if (rang == 1) attestation(c) else null
        s.ajouter(Controle(numero = c.numero, transport = t, octets = Trame(TypeTrame.KEY, 0, rang, 0, cles.publique + quatre(c.compteurEnvoi), ajout ?: ByteArray(0)).octets()))
    }

    fun bloquer(numero: String, bloque: Boolean) = agir {
        s.contact(numero)?.let { s.enregistrer(it.copy(bloque = bloque)) }
    }

    // ------------------------------------------------------------------ Famille

    /** Null si ce contact n'est pas un proche, ou s'il n'y a pas de serveur. */
    private fun attestation(c: Contact): ByteArray? {
        val cle = c.clePublique ?: return null
        val serveur = entourage?.takeIf { it.estProche(c.numero) }?.serveur ?: return null
        return LienServeur.duTelephone(cles, serveur)?.attester(cle, horloge())
    }

    /** Ce proche n'a pas encore notre attestation. Elle partira dans un accusé, sans SMS de plus. */
    private fun attestationAttendue(c: Contact) = c.pret && c.dateAttestation == 0L

    /** Notre attestation est arrivée au serveur par Internet : aucun SMS n'est nécessaire. */
    fun attestationDeposee(numero: String) = agir {
        s.contact(numero)?.let { if (it.dateAttestation == 0L) s.enregistrer(it.copy(dateAttestation = horloge())) }
    }

    /** Le serveur rend l'attestation d'un proche qui nous a déclarés par Internet. */
    fun attestationRecue(cle: ByteArray, a: ByteArray) = agir {
        if (a.size == LienServeur.TAILLE_ATTESTATION) s.contacts().firstOrNull { cle.contentEquals(it.clePublique) }?.let { retenirAttestation(it.numero, a) }
    }

    private fun retenirAttestation(numero: String, a: ByteArray) {
        val c = s.contact(numero)?.takeIf { it.peutEcrire } ?: return
        if (c.attestation == null || lireQuatre(a, 0) > lireQuatre(c.attestation, 0)) s.enregistrer(c.copy(attestation = a))
    }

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
        if (t.ajout.size >= LienServeur.TAILLE_ATTESTATION) retenirAttestation(numero, t.ajout.copyOf(LienServeur.TAILLE_ATTESTATION))
        expedierEnAttente(numero)
    }

    /** L'autre téléphone a SewaSMS, mais nous n'avons pas sa clé : on lui envoie la nôtre, il répondra par la sienne. */
    private fun demanderCle(numero: String, transport: Transport, nom: String) {
        val c = s.contact(numero) ?: Contact(numero, nom, EtatContact.NOUVEAU)
        val permis = c.etat == EtatContact.NOUVEAU || c.etat == EtatContact.ATTENTE && c.dateCle != 0L && horloge() - c.dateCle > 2 * MINUTE
        if (!permis) return
        s.enregistrer(c.copy(etat = EtatContact.ATTENTE, nbCles = c.nbCles + 1, dateCle = 0, transport = transport))
        envoyerCle(c, transport, 0)
    }

    private fun lien(c: Contact): Lien? {
        val cle = c.clePublique ?: return null
        liens[c.numero]?.let { if (it.first.contentEquals(cle)) return it.second }
        return Lien.etablir(cles, cle).also { liens[c.numero] = cle to it }
    }

    // ------------------------------------------------------------------ Messages

    fun nbSmsTexte(c: Contact, texte: String): Int {
        val k = fragments(c, texte.toByteArray().size)
        return (if (c.peutEcrire) k + Parite.optimale(k, c.tauxPerte) else SmsOrdinaire.nombre(texte)) + premierContact(c)
    }

    /** Le premier message envoie aussi notre clé : 1 SMS de plus. De même si le réseau l'avait refusée. */
    fun premierContact(c: Contact) = if (c.telephone && (c.etat == EtatContact.NOUVEAU || c.dateCle < 0)) 1 else 0

    /** SMS de secours. Un téléphone qui n'a jamais répondu ne pourra peut-être pas redemander un SMS perdu : on en prévoit plus. */
    private fun secours(c: Contact, k: Int) = if (c.peutEcrire) Parite.optimale(k, c.tauxPerte) else maxOf(1, Parite.optimale(k, maxOf(c.tauxPerte, 0.1)))

    fun nbSmsImage(c: Contact, mode: Mode) = mode.k + secours(c, mode.k) + premierContact(c)

    fun nbSmsVoix(c: Contact, octets: Int) = fragments(c, octets).let { it + secours(c, it) } + premierContact(c)

    private fun fragments(c: Contact, taille: Int) =
        (taille + SURCOUT + c.voie.capacite - 1) / c.voie.capacite

    fun envoyerTexte(numero: String, texte: String): Long? = agir {
        val c = s.contact(numero)?.takeIf { it.peutComposer } ?: return@agir null
        val k = fragments(c, texte.toByteArray().size)
        if (texte.isBlank() || k > Mode.DETAILLEE.k) return@agir null
        val id = s.ajouter(Message(numero = numero, recu = false, genre = Genre.TEXTE, texte = texte, etat = EtatMessage.ATTENTE, date = horloge()))
        envoyer(c, id)
        id
    }

    /** [octets] : l'image compressée, au plus [budget] octets. */
    fun envoyerImage(numero: String, octets: ByteArray, mode: Mode, modeMax: Mode?): Long? = agir {
        val c = s.contact(numero)?.takeIf { it.peutComposer && it.telephone } ?: return@agir null
        val max = modeMax?.takeIf { mode == Mode.APERCU }
        val id = s.ajouter(
            Message(numero = numero, recu = false, genre = Genre.IMAGE, image = s.ecrireImage(octets), mode = mode, modeMax = max, etat = EtatMessage.ATTENTE, date = horloge()),
        )
        envoyer(c, id)
        id
    }

    /** [octets] : la voix compressée. Rend null si elle ne tient pas dans un message. */
    fun envoyerVoix(numero: String, octets: ByteArray): Long? = agir {
        val c = s.contact(numero)?.takeIf { it.peutComposer && it.telephone } ?: return@agir null
        val duree = Voix.duree(octets) ?: return@agir null
        if (fragments(c, octets.size) > Mode.DETAILLEE.k) return@agir null
        val id = s.ajouter(Message(numero = numero, recu = false, genre = Genre.VOIX, image = s.ecrireImage(octets), duree = duree, etat = EtatMessage.ATTENTE, date = horloge()))
        envoyer(c, id)
        id
    }

    /** Rien n'attend l'autre téléphone, sauf si un contact vérifié a changé de clé : l'utilisateur décide alors. */
    private fun envoyer(c: Contact, idMessage: Long) {
        if (c.cleChangee) return
        if (!c.peutEcrire && premierContact(c) > 0) presenter(c) else rappelerCle(c)
        s.message(idMessage)?.let { expedierMessage(c, it) }
    }

    private fun expedierMessage(c: Contact, m0: Message, internet: Boolean = true) {
        val m = m0.copy(clair = !c.peutEcrire)
        s.modifier(m)
        if (internet && !m.clair && c.attestation != null && entourage?.parInternet(c.numero) == true && expedierRelais(c, m, internet = true)) return
        if (m.genre == Genre.TEXTE) {
            if (m.clair) return expedierOrdinaire(c, m.id, m.texte)
            // Avec un mode d'envoi moins dense que prévu, un texte très long peut ne plus tenir.
            val k = fragments(c, m.texte.toByteArray().size)
            if (k > Mode.DETAILLEE.k) etatMessage(m.id, EtatMessage.NON_ENVOYE)
            else expedier(c, m.id, TypeTrame.TXT, FORMAT_TEXTE, m.texte.toByteArray(), k)
            return
        }
        val octets = m.image?.let { s.lireImage(it) } ?: return
        if (m.genre == Genre.VOIX) {
            val k = fragments(c, octets.size)
            if (k > Mode.DETAILLEE.k) etatMessage(m.id, EtatMessage.NON_ENVOYE)
            else expedier(c, m.id, if (m.clair) TypeTrame.VOIX_CLAIR else TypeTrame.VOIX, FORMAT_VOIX, octets, k)
            return
        }
        val mode = m.mode ?: return
        // Une image préparée pour un autre transport peut ne plus tenir : un fragment de plus suffit alors.
        val k = maxOf(mode.k, fragments(c, octets.size))
        val format = if (mode == Mode.APERCU) FORMAT_APERCU or ((m.modeMax?.ordinal ?: 0) shl 4) else FORMAT_DIRECTE
        expedier(c, m.id, if (m.clair) TypeTrame.IMG_CLAIR else TypeTrame.IMG, format, octets, k)
    }

    private fun expedierOrdinaire(c: Contact, idMessage: Long, texte: String, reponse: Boolean = false) {
        s.ajouter(
            Transfert(
                numero = c.numero, idMessage = idMessage, sortant = true, type = TypeTrame.TXT, reponse = reponse, compteur = -1, k = 0, taille = 0,
                transport = Transport.BINAIRE, etat = EtatTransfert.ENVOI, bloc = texte.toByteArray(), objectif = SmsOrdinaire.nombre(texte), date = horloge(),
            ),
        )
    }

    /** Octets disponibles pour une image : B(K) = L K - 19, moins 2 pour rappeler le numéro de l'aperçu. */
    fun budget(c: Contact, mode: Mode, reponse: Boolean = false) = c.voie.capacite * mode.k - SURCOUT - if (reponse) 2 else 0

    private fun expedier(
        c0: Contact, idMessage: Long, type: TypeTrame, format: Int, contenu: ByteArray, k: Int, reponse: Boolean = false,
        taille: Int = c0.voie.capacite, transport: Transport = c0.voie, internet: Boolean = false,
    ) {
        // Relire le contact : son compteur a pu avancer.
        val c = s.contact(c0.numero) ?: return
        val l = (if (type.clair) Lien.ouvert else lien(c)) ?: return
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
                transport = transport, etat = EtatTransfert.ENVOI, bloc = l.sceller(type, compteur, k, clair),
                objectif = k + if (type == TypeTrame.RELAIS) Entraide.parite(k) else secours(c, k), date = horloge(), internet = internet,
            ),
        )
        if (!reponse) s.message(idMessage)?.let { s.modifier(it.copy(compteur = compteur)) }
    }

    /** Reprend un envoi non confirmé, sans doublon chez le destinataire. */
    fun renvoyer(idMessage: Long) = agir {
        val m = s.message(idMessage) ?: return@agir
        val c = s.contact(m.numero)?.takeIf { it.peutComposer } ?: return@agir
        if (m.recu || m.changement.supprime || m.etat !in listOf(EtatMessage.NON_CONFIRME, EtatMessage.NON_ENVOYE, EtatMessage.ANNULE)) return@agir
        val t = s.transfertsDuMessage(idMessage).lastOrNull { !it.reponse && it.bloc != null && !it.ordinaire && it.type != TypeTrame.RELAIS }
        if (t != null && t.transport == c.voie && (if (t.clair) t.prochain > 0 || !c.peutEcrire else c.pret)) {
            s.modifier(t.copy(etat = EtatTransfert.ENVOI, objectif = t.prochain + t.k + secours(c, t.k), nbRelances = 0, refus = 0))
        } else {
            t?.let { s.modifier(it.copy(etat = EtatTransfert.ANNULE, bloc = null)) }
            envoyer(c, idMessage)
        }
        etatMessage(idMessage, EtatMessage.ATTENTE)
    }

    fun annuler(idMessage: Long) = agir {
        for (t in s.transfertsDuMessage(idMessage)) if (t.actif && t.sortant) {
            abandonner(t)
            if (!t.reponse) etatMessage(idMessage, EtatMessage.ANNULE) else suivreChangement(t, false)
        }
        // Un message qui attendait la décision de l'utilisateur.
        s.message(idMessage)?.let { if (!it.recu && it.etat == EtatMessage.ATTENTE) etatMessage(idMessage, EtatMessage.ANNULE) }
    }

    private fun abandonner(t: Transfert) {
        s.modifier(t.copy(etat = EtatTransfert.ANNULE, bloc = null))
        if (t.type == TypeTrame.RELAIS) {
            if (t.prochain > 0) idDepot(t.numero, t.compteur, false)?.let { evenements.relaisAnnule(it) }
        } else if (t.prochain > 0) controle(t.numero, t.transport, TypeTrame.END, t.compteur, FIN_ENVOI, 0, ByteArray(0))
    }

    private fun etatMessage(id: Long, e: EtatMessage) {
        val m = s.message(id) ?: return
        if (m.etat != e) s.modifier(m.copy(etat = e))
    }

    // ------------------------------------------------------------------ Entraide

    /** Le format et le contenu d'un message, tels qu'ils voyagent dans son bloc chiffré. */
    private fun contenu(m: Message): Pair<Int, ByteArray>? = when (m.genre) {
        Genre.TEXTE -> FORMAT_TEXTE to m.texte.toByteArray()
        Genre.VOIX -> m.image?.let { s.lireImage(it) }?.let { FORMAT_VOIX to it }
        Genre.IMAGE -> m.image?.let { s.lireImage(it) }?.let {
            (if (m.mode == Mode.APERCU) FORMAT_APERCU or ((m.modeMax?.ordinal ?: 0) shl 4) else FORMAT_DIRECTE) to it
        }
    }

    private fun fragmentsRelayes(taille: Int, utile: Int) = (taille + SURCOUT + utile - 1) / utile

    /** SMS que l'entraide devra envoyer pour ce message, ou null s'il est trop long pour être relayé. */
    fun nbSmsRelais(m: Message): Int? = lire {
        val k = fragmentsRelayes(contenu(m)?.second?.size ?: return@lire null, Marquage.UTILE)
        if (k > Mode.DETAILLEE.k) null else k + Entraide.parite(k)
    }

    /** Seul un message destiné à un proche, et qui n'est pas arrivé, peut être confié. */
    fun peutConfier(c: Contact, m: Message) = !m.recu && c.pret && c.attestation != null && !m.changement.supprime && entourage?.estProche(c.numero) == true &&
        m.etat in listOf(EtatMessage.ATTENTE, EtatMessage.NON_ENVOYE, EtatMessage.NON_CONFIRME, EtatMessage.ANNULE)

    /** Prépare un message pour l'entraide. Aucun SMS ne part de ce téléphone. [reduit] : l'opérateur bloque Secours 1. */
    fun confier(idMessage: Long, reduit: Boolean = false): Boolean = agir {
        val m = s.message(idMessage) ?: return@agir false
        val c = s.contact(m.numero)?.takeIf { peutConfier(it, m) } ?: return@agir false
        for (t in s.transfertsDuMessage(idMessage)) if (t.actif && t.sortant) s.modifier(t.copy(etat = EtatTransfert.ANNULE, bloc = null))
        val prepare = m.copy(clair = false, etat = EtatMessage.ATTENTE).also { s.modifier(it) }
        expedierRelais(c, prepare, reduit = reduit).also { if (!it) s.modifier(m) }
    }

    /** Faux si le message est trop long. */
    private fun expedierRelais(c: Contact, m: Message, internet: Boolean = false, reduit: Boolean = false): Boolean {
        val (format, octets) = contenu(m) ?: return false
        val utile = if (reduit) Marquage.UTILE_REDUIT else Marquage.UTILE
        val k = fragmentsRelayes(octets.size, utile)
        if (k > Mode.DETAILLEE.k) return false
        expedier(c, m.id, TypeTrame.RELAIS, format, octets, k, taille = utile, transport = if (reduit) Transport.SIMPLE else Transport.UNICODE, internet = internet)
        return true
    }

    /** Internet n'a rien donné : le message part en SMS. */
    private fun passerAuxSms(t: Transfert) {
        s.modifier(t.copy(etat = EtatTransfert.ECHEC, bloc = null))
        val c = s.contact(t.numero) ?: return
        val m = t.idMessage?.let { s.message(it) }?.takeIf { it.etat == EtatMessage.ATTENTE } ?: return
        expedierMessage(c, m, internet = false)
    }

    /** Envois à déposer au serveur. Si [Transfert.prochain] n'est pas nul, le destinataire a demandé des SMS de plus. */
    fun aConfier(): List<Transfert> = lire { s.transfertsActifs().filter { it.type == TypeTrame.RELAIS && it.sortant && it.etat == EtatTransfert.ENVOI && it.bloc != null } }

    fun depot(idTransfert: Long): Depot? = lire {
        val t = s.transfert(idTransfert)?.takeIf { it.type == TypeTrame.RELAIS && it.sortant } ?: return@lire null
        val bloc = t.bloc ?: return@lire null
        val c = s.contact(t.numero) ?: return@lire null
        val l = lien(c) ?: return@lire null
        // Le contenu est relu dans le bloc : le message a pu être modifié depuis.
        val clair = l.relire(t.type, t.compteur, t.k, bloc) ?: return@lire null
        val taille = ((clair[1].toInt() and 0xFF) shl 8) or (clair[2].toInt() and 0xFF)
        val tid = (t.compteur and 0xFFFF).toInt()
        Depot(
            id = idDepot(l, t.compteur, false), destinataire = c.clePublique!!, k = t.k, aEnvoyer = t.k + Entraide.parite(t.k),
            engagement = hmac(l.cleEngagement(t.compteur, false), byteArrayOf(clair[0]) + clair.copyOfRange(3, 3 + taille)),
            fragments = List(2 * t.k + Entraide.parite(t.k)) { idx ->
                Trame(TypeTrame.RELAIS, tid, idx, t.k, l.marquer(tid, idx, t.k, ReedSolomon.fragment(bloc, t.k, idx))).octets()
            },
        )
    }

    private fun idDepot(l: Lien, compteur: Long, recu: Boolean) = hmac(l.cleEngagement(compteur, recu), "SewaSMS depot".toByteArray()).copyOf(16)

    private fun idDepot(numero: String, compteur: Long, recu: Boolean) = s.contact(numero)?.let { lien(it) }?.let { idDepot(it, compteur, recu) }

    /** Ce que le serveur annonce à propos d'un message confié. */
    fun suivre(idTransfert: Long, suivi: SuiviRelais) = agir {
        val t = s.transfert(idTransfert)?.takeIf { it.type == TypeTrame.RELAIS && it.sortant && it.actif } ?: return@agir
        val m = t.idMessage?.let { s.message(it) }
        when (suivi) {
            SuiviRelais.CONFIE -> {
                s.modifier(t.copy(etat = EtatTransfert.ATTENTE, prochain = t.objectif, echeance = horloge() + if (t.internet) MINUTE else 2 * JOUR))
                if (!t.internet && m?.etat == EtatMessage.ATTENTE) etatMessage(m.id, EtatMessage.CONFIE)
            }
            SuiviRelais.ENVOYE -> if (m?.etat == EtatMessage.CONFIE) etatMessage(m.id, EtatMessage.RELAYE)
            SuiviRelais.RECU -> {
                s.modifier(t.copy(etat = EtatTransfert.TERMINE, bloc = null))
                m?.let { etatMessage(it.id, EtatMessage.RECU) }
            }
            SuiviRelais.REFUSE, SuiviRelais.EXPIRE -> if (t.internet) passerAuxSms(t) else {
                s.modifier(t.copy(etat = EtatTransfert.ECHEC, bloc = null))
                m?.let { etatMessage(it.id, if (it.etat == EtatMessage.RELAYE) EtatMessage.NON_CONFIRME else EtatMessage.NON_ENVOYE) }
            }
        }
    }

    /** La même annonce, quand le serveur ne connaît que le numéro du dépôt. */
    fun suivre(idDepot: ByteArray, suivi: SuiviRelais) {
        val t = lire { s.transfertsActifs().firstOrNull { it.type == TypeTrame.RELAIS && it.sortant && idDepot.contentEquals(idDepot(it.numero, it.compteur, false)) } }
        if (t != null) suivre(t.id, suivi)
    }

    /** Pour signaler un message reçu par l'entraide. Null s'il a été reçu autrement, ou modifié depuis. */
    fun preuve(idMessage: Long): Preuve? = lire {
        val m = s.message(idMessage)?.takeIf { it.recu && it.changement == Changement.AUCUN && it.nette != EtatNette.OBTENUE } ?: return@lire null
        val t = s.transfert(m.numero, false, m.compteur)?.takeIf { it.type == TypeTrame.RELAIS } ?: return@lire null
        val l = s.contact(m.numero)?.let { lien(it) } ?: return@lire null
        val (format, octets) = contenu(m) ?: return@lire null
        Preuve(idDepot(l, t.compteur, true), byteArrayOf(format.toByte()) + octets, l.cleEngagement(t.compteur, true))
    }

    /** Le SMS vient du numéro d'un relais : seule la marque dit qui l'a écrit. */
    private fun recevoirRelais(f: Trame) {
        val donnees = Marquage.sansBourrage(f.donnees)
        val (c, fragment) = s.contacts().filter { it.peutEcrire }
            .mapNotNull { c -> lien(c)?.reconnaitre(f.tid, f.idx, f.k, donnees)?.let { c to it } }.singleOrNull() ?: return
        if (c.bloque) return
        recevoirFragment(c, lien(c)!!, c.transport, Trame(f.type, f.tid, f.idx, f.k, fragment))
    }

    // ------------------------------------------------------------------ Version nette

    fun demanderNette(idMessage: Long) = agir {
        val m = s.message(idMessage) ?: return@agir
        val mode = m.modeMax ?: return@agir
        val c = s.contact(m.numero)?.takeIf { it.peutEcrire } ?: return@agir
        if (!m.recu || m.nette == EtatNette.OBTENUE || m.nette == EtatNette.INDISPONIBLE) return@agir
        val n = m.nbDemandes + 1
        rappelerCle(c)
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
        if (t.type != TypeTrame.RELAIS && s.contact(numero)?.bloque == true) return@agir
        if (t.type == TypeTrame.KEY) return@agir recevoirCle(numero, transport, t, nomInconnu)
        if (t.type == TypeTrame.RELAIS) return@agir recevoirRelais(t)
        if (t.type.clair) return@agir recevoirClair(numero, transport, t, nomInconnu)
        val connu = s.contact(numero)
        val c = connu?.takeIf { it.peutEcrire }
        if (c == null) {
            val message = t.type == TypeTrame.TXT || t.type == TypeTrame.IMG || t.type == TypeTrame.VOIX
            if (message && connu?.etat != EtatContact.SUSPENDU) illisibles += numero
            if (message || connu?.etat == EtatContact.ATTENTE) demanderCle(numero, transport, nomInconnu(numero))
            return@agir
        }
        val l = lien(c) ?: return@agir
        when (t.type) {
            TypeTrame.TXT, TypeTrame.IMG, TypeTrame.VOIX -> recevoirFragment(c, l, transport, t)
            TypeTrame.TEST -> recevoirTest(c, l, transport, t)
            TypeTrame.BILAN -> recevoirBilan(c, l, t)
            // N'est jamais envoyée seule.
            TypeTrame.ATTESTATION -> {}
            else -> {
                // END parle d'un transfert de l'autre téléphone, les autres trames d'un transfert parti d'ici.
                val compteur = completer(t.tid, if (t.type == TypeTrame.END) c.compteurReception else c.compteurEnvoi)
                val d = l.verifier(t.type, compteur, t.idx, t.k, t.donnees) ?: return@agir
                if (t.type == TypeTrame.ACK && t.ajout.size >= TAILLE_AJOUT)
                    l.verifier(TypeTrame.ATTESTATION, 0, 0, 0, t.ajout.copyOf(TAILLE_AJOUT))?.let { retenirAttestation(numero, it) }
                if (t.type == TypeTrame.END) recevoirFin(c, compteur, t.idx)
                else {
                    val tr = s.transfert(numero, true, compteur) ?: return@agir
                    when (t.type) {
                        TypeTrame.GET -> recevoirDemande(c, transport, tr, t.idx, Mode.entries.getOrNull(d[0].toInt()))
                        TypeTrame.REQ -> recevoirRequete(tr, t.idx, d[0].toInt() and 0xFF)
                        // L'attestation a pu mettre à jour le contact.
                        else -> recevoirAccuse(s.contact(numero)!!, tr, d[0].toInt() and 0xFF, d[1].toInt() and 0xFF)
                    }
                }
            }
        }
    }

    private fun recevoirClair(numero: String, transport: Transport, t: Trame, nomInconnu: (String) -> String) {
        val c = s.contact(numero) ?: Contact(numero, nomInconnu(numero), EtatContact.NOUVEAU).also { s.enregistrer(it) }
        if (c.etat == EtatContact.SUSPENDU) return
        recevoirFragment(c, Lien.ouvert, transport, t)
        // Sa clé s'est perdue : ce qu'il vient d'envoyer prouve qu'il a SewaSMS.
        if (!c.peutEcrire && s.transfert(numero, false, completer(t.tid, c.compteurReception))?.etat == EtatTransfert.TERMINE) demanderCle(numero, transport, c.nom)
    }

    /** Un SMS ordinaire, de n'importe quel expéditeur. [signaler] : faux si une autre application SMS affiche déjà une notification. */
    fun recevoirOrdinaire(numero: String, texte: String, signaler: Boolean = true, nomInconnu: (String) -> String = { it }) = agir {
        if (texte.isBlank() || s.contact(numero)?.bloque == true) return@agir
        val c = s.contact(numero) ?: Contact(numero, nomInconnu(numero), EtatContact.NOUVEAU).also { s.enregistrer(it) }
        val m = Message(numero = numero, recu = true, genre = Genre.TEXTE, texte = texte, etat = EtatMessage.ARRIVE, date = horloge(), lu = false, clair = true)
        val id = s.ajouter(m)
        if (signaler) evenements.messageRecu(c, m.copy(id = id))
    }

    /** Reprend les SMS déjà présents dans le téléphone, sauf ceux que SewaSMS a reçus ou envoyés lui-même. */
    fun importer(anciens: List<Message>, nomInconnu: (String) -> String) = agir {
        for ((numero, liste) in anciens.groupBy { it.numero }) {
            val connus = s.messages(numero).filter { it.genre == Genre.TEXTE }
            val nouveaux = liste.filter { m ->
                (m.recu || !m.texte.startsWith(CORRECTION)) && connus.none {
                    val ecart = kotlin.math.abs(it.date - m.date)
                    // Un texte envoyé a pu être modifié depuis : sa date suffit alors à le reconnaître.
                    it.recu == m.recu && (it.texte == m.texte && ecart < 10 * MINUTE || !m.recu && it.ordinaire && ecart < MINUTE)
                }
            }
            if (nouveaux.isEmpty()) continue
            if (s.contact(numero) == null) s.enregistrer(Contact(numero, nomInconnu(numero), EtatContact.NOUVEAU))
            nouveaux.forEach { s.ajouter(it) }
        }
    }

    /** Notre clé n'a pas pu partir : l'utilisateur doit savoir qu'un message reste illisible. */
    private fun signalerIllisible(numero: String) {
        val c = s.contact(numero)?.takeIf { !it.peutEcrire } ?: return
        if (!illisibles.remove(numero) || s.messages(numero).any { it.etat == EtatMessage.ILLISIBLE && horloge() - it.date < 10 * MINUTE }) return
        val m = Message(numero = numero, recu = true, genre = Genre.TEXTE, etat = EtatMessage.ILLISIBLE, date = horloge(), lu = false, clair = true)
        evenements.messageRecu(c, m.copy(id = s.ajouter(m)))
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
            // L'accusé s'est sans doute perdu. Un SMS relayé peut arriver longtemps après les autres : il ne prouve rien.
            if (t.type != TypeTrame.RELAIS && maintenant - t.derniereActivite > 20 * SECONDE) {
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
        if (!n.clair && compteur >= c.compteurReception) s.enregistrer(s.contact(c.numero)!!.copy(compteurReception = compteur + 1))
        if (n.type == TypeTrame.RELAIS) idDepot(c.numero, compteur, true)?.let { evenements.relaisRecu(it) }
        if (n.type != TypeTrame.RELAIS || entourage?.enLigne != true) accuser(n, transport)
        livrer(c, n, clair)
    }

    private fun livrer(c: Contact, t: Transfert, clair: ByteArray) {
        val format = clair[0].toInt() and 0xFF
        val taille = ((clair[1].toInt() and 0xFF) shl 8) or (clair[2].toInt() and 0xFF)
        if (3 + taille > clair.size) return
        val contenu = clair.copyOfRange(3, 3 + taille)
        if (t.type != TypeTrame.RELAIS && t.type.vocal != (format and 0x0F == FORMAT_VOIX)) return
        // Sans chiffrement, seul un nouveau message est accepté : personne ne doit pouvoir modifier les nôtres.
        if (t.clair && (format and 0x0F) !in listOf(FORMAT_APERCU, FORMAT_DIRECTE, FORMAT_VOIX)) return
        val base = Message(numero = c.numero, recu = true, genre = Genre.IMAGE, etat = EtatMessage.ARRIVE, compteur = t.compteur, date = horloge(), lu = false, clair = t.clair)
        val mode = Mode.entries.lastOrNull { it.k <= t.k } ?: Mode.APERCU
        val m = when (format and 0x0F) {
            FORMAT_TEXTE -> base.copy(genre = Genre.TEXTE, texte = String(contenu))
            FORMAT_VOIX -> base.copy(genre = Genre.VOIX, duree = Voix.duree(contenu) ?: return, image = s.ecrireImage(contenu))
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
            FORMAT_MODIFICATION, FORMAT_SUPPRESSION -> return changer(c, contenu, format and 0x0F == FORMAT_SUPPRESSION, base)
            else -> return
        }
        if (dejaRecuParInternet(m, contenu)) return
        evenements.messageRecu(c, m.copy(id = s.ajouter(m)))
    }

    /** L'expéditeur n'a pas su que son envoi par Internet était arrivé, et l'a refait par SMS. */
    private fun dejaRecuParInternet(m: Message, contenu: ByteArray) = s.messages(m.numero).takeLast(20).any {
        it.recu && it.genre == m.genre && m.date - it.date < 5 * MINUTE && it.compteur != m.compteur &&
            contenu(it)?.second.contentEquals(contenu) && s.transfert(m.numero, false, it.compteur)?.type == TypeTrame.RELAIS && s.transfert(m.numero, false, m.compteur)?.type != TypeTrame.RELAIS
    }

    /** L'expéditeur a modifié ou supprimé l'un de ses messages. */
    private fun changer(c: Contact, contenu: ByteArray, supprimer: Boolean, base: Message) {
        if (contenu.size < 2) return
        val compteur = completer(((contenu[0].toInt() and 0xFF) shl 8) or (contenu[1].toInt() and 0xFF), c.compteurReception)
        val texte = String(contenu, 2, contenu.size - 2)
        val cible = s.messages(c.numero).lastOrNull { it.recu && !it.ordinaire && it.compteur == compteur }
        if (cible != null) {
            if (cible.changement.supprime) return
            if (supprimer) {
                s.effacerImage(cible)
                s.modifier(vide(cible).copy(changement = Changement.SUPPRIME, lu = true))
            } else if (cible.genre == Genre.TEXTE) s.modifier(cible.copy(texte = texte, changement = Changement.MODIFIE))
            return
        }
        val t = s.transfert(c.numero, false, compteur)
        // Déjà reçu, puis effacé ici : il ne doit pas réapparaître.
        if (t?.etat == EtatTransfert.TERMINE) return
        // Pas encore reçu : le message d'origine ne doit plus s'afficher s'il arrive en retard.
        val fin = if (supprimer) EtatTransfert.ANNULE else EtatTransfert.TERMINE
        if (t != null) {
            s.modifier(t.copy(etat = fin))
            s.effacerFragments(t.id)
        } else s.ajouter(
            Transfert(numero = c.numero, sortant = false, type = TypeTrame.TXT, compteur = compteur, k = 1, taille = 0, transport = c.transport, etat = fin, date = horloge()),
        )
        if (supprimer) return
        val m = base.copy(genre = Genre.TEXTE, texte = texte, compteur = compteur, changement = Changement.MODIFIE)
        evenements.messageRecu(c, m.copy(id = s.ajouter(m)))
    }

    private fun recevoirRequete(t: Transfert, rang: Int, manque: Int) {
        if (rang <= t.derniereRequete || t.bloc == null || manque !in 1..t.k) return
        if (t.etat != EtatTransfert.ATTENTE && t.etat != EtatTransfert.NON_CONFIRME) return
        if (horloge() - t.date > 7 * JOUR) return
        s.modifier(t.copy(derniereRequete = rang, etat = EtatTransfert.ENVOI, objectif = t.prochain + manque + 1, nbRelances = 0))
        if (!t.reponse && t.type != TypeTrame.RELAIS) t.idMessage?.let { etatMessage(it, EtatMessage.EN_COURS) }
    }

    private fun recevoirAccuse(c: Contact, t: Transfert, recus: Int, rangMax: Int) {
        if (t.etat == EtatTransfert.TERMINE || t.etat == EtatTransfert.ANNULE) return
        s.modifier(t.copy(etat = EtatTransfert.TERMINE, bloc = null))
        if (!t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.RECU) }
        if (t.type == TypeTrame.RELAIS) idDepot(c.numero, t.compteur, false)?.let { evenements.relaisRecu(it) }
        if (t.type != TypeTrame.RELAIS && rangMax >= 8 && recus in 1..rangMax && t.prochain <= ReedSolomon.INDICES) {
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

    private fun accuser(t: Transfert, transport: Transport) {
        val c = s.contact(t.numero) ?: return
        val ajout = if (attestationAttendue(c)) attestation(c)?.let { lien(c)?.signer(TypeTrame.ATTESTATION, 0, 0, 0, it) } else null
        controle(t.numero, transport, TypeTrame.ACK, t.compteur, 0, 0, byteArrayOf(t.recus.toByte(), t.rangMax.toByte()), ajout ?: ByteArray(0))
    }

    private fun controle(numero: String, transport: Transport, type: TypeTrame, compteur: Long, idx: Int, k: Int, d: ByteArray, ajout: ByteArray = ByteArray(0)) {
        val l = s.contact(numero)?.let { lien(it) } ?: return
        s.ajouter(Controle(numero = numero, transport = transport, octets = Trame(type, (compteur and 0xFFFF).toInt(), idx, k, l.signer(type, compteur, idx, k, d), ajout).octets()))
    }

    /** Durée de silence après laquelle on redemande des fragments : 5 tau, 15 s au minimum, doublée à chaque relance. */
    private fun silence(t: Transfert, maintenant: Long): Long {
        // Un relais envoie 20 SMS par heure au plus, et le serveur remplace lui-même les relais muets.
        if (t.type == TypeTrame.RELAIS) return 10 * MINUTE shl minOf(t.nbRelances, RELANCES)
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
        s.transfertsActifs().filter { it.etat == EtatTransfert.ENVOI && it.bloc != null && it.type != TypeTrame.RELAIS }
            .minWithOrNull(compareBy({ it.type != TypeTrame.TXT }, { it.id }))?.let { t ->
                if (t.ordinaire) return@lire SmsSortant(t.numero, t.transport, ByteArray(0), transfert = t.id, texte = String(t.bloc!!))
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
            val trame = Trame.lire(c.octets)
            if (trame?.type == TypeTrame.ACK && trame.ajout.size >= TAILLE_AJOUT && envoye) s.contact(c.numero)?.let { s.enregistrer(it.copy(dateAttestation = maintenant)) }
            if (trame?.type == TypeTrame.KEY) {
                s.contact(c.numero)?.let { k ->
                    if (envoye) s.enregistrer(k.copy(dateCle = maintenant, dateAttestation = if (trame.ajout.size < LienServeur.TAILLE_ATTESTATION) k.dateAttestation else maintenant))
                    else {
                        s.enregistrer(k.copy(dateCle = -1, nbCles = if (k.etat == EtatContact.ATTENTE) maxOf(0, k.nbCles - 1) else k.nbCles))
                        signalerIllisible(k.numero)
                    }
                }
            }
        }
        sms.transfert?.let { id ->
            // L'accusé ou une annulation a pu arriver pendant l'envoi.
            val t = s.transfert(id)?.takeIf { it.etat == EtatTransfert.ENVOI } ?: return@let
            if (!envoye) {
                // Un SMS ordinaire a pu partir en partie : le renvoyer seul risquerait un doublon.
                val fini = t.ordinaire || t.refus + 1 >= REFUS
                s.modifier(t.copy(refus = t.refus + 1, etat = if (fini) EtatTransfert.ECHEC else t.etat))
                if (fini && !t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.NON_ENVOYE) }
                if (fini && t.reponse) suivreChangement(t, false)
                return@let
            }
            if (t.ordinaire) {
                s.modifier(t.copy(prochain = t.objectif, etat = EtatTransfert.TERMINE, bloc = null))
                if (t.reponse) suivreChangement(t, true) else t.idMessage?.let { etatMessage(it, EtatMessage.ENVOYE) }
                return@let
            }
            val fini = t.prochain + 1 >= t.objectif
            s.modifier(
                t.copy(
                    prochain = t.prochain + 1, refus = 0, etat = if (fini) EtatTransfert.ATTENTE else t.etat, derniereActivite = maintenant,
                    echeance = maintenant + if (t.nbRelances == 0) MINUTE else 2 * MINUTE,
                ),
            )
            if (!t.reponse) t.idMessage?.let { etatMessage(it, EtatMessage.EN_COURS) } else if (fini) suivreChangement(t, true)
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
                    // Un téléphone qui n'est pas relié ne peut pas accuser réception : inutile d'insister.
                    val seul = t.type == TypeTrame.RELAIS || t.clair && s.contact(t.numero)?.peutEcrire != true
                    if (t.internet) passerAuxSms(t)
                    else if (t.nbRelances == 0 && !seul) s.modifier(t.copy(etat = EtatTransfert.ENVOI, objectif = t.prochain + 1, nbRelances = 1))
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
            val dates = s.transfertsActifs().mapNotNull { t ->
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
        private const val CORRECTION = "Correction : "
        private const val RELANCES = 3
        private const val TAILLE_AJOUT = LienServeur.TAILLE_ATTESTATION + TAILLE_CODE
        private const val REFUS = 3
        private const val FORMAT_TEXTE = 1
        private const val FORMAT_APERCU = 2
        private const val FORMAT_DIRECTE = 3
        private const val FORMAT_REPONSE = 4
        private const val FORMAT_MODIFICATION = 5
        private const val FORMAT_SUPPRESSION = 6
        private const val FORMAT_VOIX = 7
        private const val FIN_ENVOI = 0
        private const val FIN_NETTE = 2
    }
}
