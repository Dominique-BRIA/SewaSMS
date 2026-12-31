package sewachat.protocole

import org.junit.Assert.*
import org.junit.Test
import sewachat.protocole.Entraide.Candidat
import sewachat.protocole.Entraide.Compteurs
import sewachat.scenarios.Banc
import sewachat.scenarios.StockageMemoire
import kotlin.random.Random

class EntraideTest {
    private val serveur = Cles.nouvelles()

    // ------------------------------------------------------------------ Limites et répartition

    @Test fun capacite() {
        assertEquals(20, Entraide.capacite(Compteurs(50)))
        assertEquals(3, Entraide.capacite(Compteurs(50, relayesJour = 47)))
        assertEquals(5, Entraide.capacite(Compteurs(50, relayesHeure = 15)))
        assertEquals("les SMS personnels comptent", 8, Entraide.capacite(Compteurs(70, relayesJour = 12, personnelsJour = 180)))
        assertEquals(0, Entraide.capacite(Compteurs(10, relayesJour = 30)))
        assertEquals("70 au plus, même si le téléphone annonce davantage", 1, Entraide.capacite(Compteurs(500, relayesJour = 69)))
        assertEquals(0, Entraide.capacite(Compteurs(50, destinatairesJour = 5)))
        assertEquals(20, Entraide.capacite(Compteurs(50, destinatairesJour = 5, dejaAide = true)))
    }

    @Test fun laFamilleDAbord() {
        val candidats = listOf(
            Candidat("inconnu", Entraide.INCONNU, true, 20),
            Candidat("proche", Entraide.PROCHE_EXPEDITEUR, false, 5),
            Candidat("commun", Entraide.PROCHE_COMMUN, false, 4),
            Candidat("commun, même opérateur", Entraide.PROCHE_COMMUN, true, 2),
        )
        assertEquals(listOf("commun, même opérateur" to 2), Entraide.repartir(2, candidats))
        assertEquals(listOf("commun, même opérateur" to 2, "commun" to 4, "proche" to 5, "inconnu" to 3), Entraide.repartir(14, candidats))
        assertNull(Entraide.repartir(32, candidats))
        assertNull(Entraide.repartir(14, candidats, resteInconnus = 2))
    }

    @Test fun messageTropLongPourUneHeure() {
        val c = Compteurs(50, relayesHeure = 5)
        val maintenant = listOf(Candidat("tante", 0, true, Entraide.capacite(c)))
        val jour = listOf(Candidat("tante", 0, true, Entraide.capacite(c, toutDeSuite = false)))
        assertEquals(listOf("tante" to 15), Entraide.repartirParEtapes(36, maintenant, jour))
        assertNull("jamais commencé s'il ne peut pas finir", Entraide.repartirParEtapes(51, maintenant, jour))
        assertEquals(listOf("tante" to 9), Entraide.repartirParEtapes(9, maintenant, jour))
        val inconnus = List(3) { Candidat(it, Entraide.INCONNU, true, 20) }
        assertNull(Entraide.repartirParEtapes(31, inconnus, inconnus))
    }

    /** Le théorème du dossier, comparé à toutes les répartitions possibles. */
    @Test fun repartitionOptimale() {
        val h = Random(8)
        repeat(400) {
            val c = List(h.nextInt(1, 5)) { Candidat(it, h.nextInt(3), h.nextBoolean(), h.nextInt(0, 5)) }
            val n = h.nextInt(1, 12)
            val trouvee = Entraide.repartir(n, c, 1000)
            var toutes = listOf(emptyList<Int>())
            for (x in c) toutes = toutes.flatMap { l -> (0..x.capacite).map { l + it } }
            toutes = toutes.filter { it.sum() == n }
            assertEquals(toutes.isEmpty(), trouvee == null)
            if (trouvee == null) return@repeat
            val parts = List(c.size) { i -> trouvee.firstOrNull { it.first == i }?.second ?: 0 }
            fun auDela(p: List<Int>, r: Int) = p.indices.filter { c[it].rang >= r }.sumOf { p[it] }
            for (r in 0..5) assertEquals(toutes.minOf { auDela(it, r) }, auDela(parts, r))
            val egales = toutes.filter { p -> (0..5).all { auDela(p, it) == auDela(parts, it) } }
            assertEquals(egales.minOf { p -> p.count { it > 0 } }, parts.count { it > 0 })
        }
    }

    // ------------------------------------------------------------------ Preuves

    @Test fun attestations() {
        val awa = Cles.nouvelles()
        val bello = Cles.nouvelles()
        val date = 1_800_000_000_000L
        val a = LienServeur.duTelephone(bello, serveur.publique)!!.attester(awa.publique, date)
        assertEquals(LienServeur.TAILLE_ATTESTATION, a.size)
        val vuDuServeur = LienServeur.duServeur(serveur, bello.publique)!!
        assertEquals(date, vuDuServeur.verifierAttestation(awa.publique, a))
        assertNull("elle ne vaut que pour Awa", vuDuServeur.verifierAttestation(Cles.nouvelles().publique, a))
        assertNull("Awa ne peut pas l'écrire à la place de Bello", vuDuServeur.verifierAttestation(awa.publique, LienServeur.duTelephone(awa, serveur.publique)!!.attester(awa.publique, date)))
        assertNull(vuDuServeur.verifierAttestation(awa.publique, a.copyOf().also { it[0]++ }))
    }

    @Test fun demandesSignees() {
        val moi = Cles.nouvelles()
        val t = LienServeur.duTelephone(moi, serveur.publique)!!
        val s = LienServeur.duServeur(serveur, moi.publique)!!
        val corps = "{}".toByteArray()
        val signature = t.signer("POST", "/messages", 5, corps)
        assertTrue(s.verifier("POST", "/messages", 5, corps, signature))
        assertFalse(s.verifier("POST", "/messages", 6, corps, signature))
        assertFalse(s.verifier("POST", "/liens", 5, corps, signature))
        assertFalse(s.verifier("POST", "/messages", 5, "{ }".toByteArray(), signature))
        assertNull(LienServeur.duServeur(serveur, ByteArray(32)))
    }

    @Test fun enveloppes() {
        val relais = Cles.nouvelles()
        val id = Random(1).nextBytes(16)
        val e = Enveloppe.fermer(relais.publique, id, "+237677000002")!!
        assertEquals("+237677000002", Enveloppe.ouvrir(relais, id, e))
        assertNull(Enveloppe.ouvrir(Cles.nouvelles(), id, e))
        assertNull("elle ne vaut que pour ce message", Enveloppe.ouvrir(relais, ByteArray(16), e))
        assertNull(Enveloppe.fermer(relais.publique, id, "+2376770000021234"))
    }

    // ------------------------------------------------------------------ De bout en bout

    private fun banc(famille: Boolean = true, perte: Double = 0.0) = Banc({ StockageMemoire() }, perte).also {
        it.serveur = serveur.publique
        if (famille) {
            it.a.repertoire += it.b.numero
            it.b.repertoire += it.a.numero
        }
    }

    private fun Banc.contactDeA() = a.s.contact(b.numero)!!
    private fun Banc.dernier(t: Banc.Telephone, autre: Banc.Telephone) = t.s.messages(autre.numero).last()

    /** Un relais envoie ces SMS : ils arrivent d'un numéro inconnu, après leur codage réel. */
    private fun Banc.relayer(d: Depot, rangs: Iterable<Int>, t: Transport = Transport.UNICODE) {
        for (i in rangs) {
            val o = d.fragments[i]
            val recu = if (t == Transport.BINAIRE) o else Transport.versTexte(t, o).also { assertTrue(it.length <= if (t == Transport.UNICODE) 70 else 160) }
                .let { Transport.depuisTexte(it)!!.second }
            b.moteur.recevoir("+237655000009", t, recu)
        }
    }

    @Test fun attestationSansSmsDePlus() {
        val x = banc()
        x.lier()
        assertEquals(1, x.a.envoyes)
        assertEquals("la réponse de B emporte son attestation", 1, x.b.envoyes)
        val a = x.contactDeA().attestation!!
        assertNotNull(LienServeur.duServeur(serveur, x.b.cles.publique)!!.verifierAttestation(x.a.cles.publique, a))
        assertTrue(x.b.s.contact(x.a.numero)!!.dateAttestation > 0)

        // Dans l'autre sens, elle voyage dans le premier accusé.
        repeat(2) {
            x.b.moteur.envoyerTexte(x.a.numero, "Bonjour")
            x.attendre(20)
        }
        assertEquals("une clé et deux accusés", 3, x.a.envoyes)
        assertTrue(x.contactDeA().dateAttestation > 0)
        assertNotNull(LienServeur.duServeur(serveur, x.a.cles.publique)!!.verifierAttestation(x.b.cles.publique, x.b.s.contact(x.a.numero)!!.attestation!!))
    }

    @Test fun unInconnuNEstPasUnProche() {
        val x = banc(famille = false)
        x.lier()
        x.b.moteur.envoyerTexte(x.a.numero, "Bonjour")
        x.attendre(20)
        assertNull(x.contactDeA().attestation)
        assertNull(x.b.s.contact(x.a.numero)!!.attestation)
        x.a.issue = Issue.REFUSE
        val id = x.a.moteur.envoyerTexte(x.b.numero, "Bonjour")!!
        x.attendre(60)
        assertFalse(x.a.moteur.confier(id))
    }

    @Test fun messageRelaye() {
        for (t in Transport.entries) {
            val x = banc()
            x.lier()
            x.a.issue = Issue.REFUSE
            val texte = "Le bus de Garoua arrive à 17 h. ".repeat(20)
            val id = x.a.moteur.envoyerTexte(x.b.numero, texte)!!
            x.attendre(60)
            assertEquals(EtatMessage.NON_ENVOYE, x.a.s.message(id)!!.etat)
            val prevu = x.a.moteur.nbSmsRelais(x.a.s.message(id)!!)!!
            assertTrue(x.a.moteur.confier(id, reduit = t == Transport.SIMPLE))
            val envoi = x.a.moteur.aConfier().single()
            val d = x.a.moteur.depot(envoi.id)!!
            if (t != Transport.SIMPLE) assertEquals(prevu, d.aEnvoyer)
            assertEquals(d.aEnvoyer + d.k, d.fragments.size)
            assertArrayEquals(x.b.cles.publique, d.destinataire)
            assertNull("aucun SMS ne part de ce téléphone", x.a.moteur.prochainSms())
            x.a.moteur.suivre(envoi.id, SuiviRelais.CONFIE)
            assertEquals(EtatMessage.CONFIE, x.a.s.message(id)!!.etat)

            // Le premier SMS se perd, la parité le remplace ; une copie tardive ne crée pas de doublon.
            x.relayer(d, 1 until d.aEnvoyer, t)
            x.relayer(d, 0 until d.aEnvoyer, t)
            assertEquals(texte, x.dernier(x.b, x.a).texte)
            assertEquals(1, x.b.s.messages(x.a.numero).size)
            assertNull("le relais n'apparaît nulle part", x.b.s.contact("+237655000009"))
            x.a.moteur.suivre(envoi.id, SuiviRelais.ENVOYE)
            assertEquals(EtatMessage.RELAYE, x.a.s.message(id)!!.etat)
            x.attendre(20)
            assertEquals("B l'a confirmé par SMS", EtatMessage.RECU, x.a.s.message(id)!!.etat)
        }
    }

    @Test fun voixEtPhotoRelayees() {
        val x = banc()
        x.lier()
        x.a.issue = Issue.REFUSE
        val photo = Random(2).nextBytes(2000)
        val id = x.a.moteur.envoyerImage(x.b.numero, photo, Mode.ECONOMIQUE, null)!!
        x.attendre(60)
        assertTrue(x.a.moteur.confier(id))
        val d = x.a.moteur.depot(x.a.moteur.aConfier().single().id)!!
        x.relayer(d, d.fragments.indices.shuffled(Random(3)).take(d.k))
        val recu = x.dernier(x.b, x.a)
        assertEquals(Genre.IMAGE, recu.genre)
        assertArrayEquals(photo, x.b.s.lireImage(recu.image!!))
        verifierPreuve(x, d, recu)
    }

    private fun verifierPreuve(x: Banc, d: Depot, recu: Message) {
        val p = x.b.moteur.preuve(recu.id)!!
        assertArrayEquals(d.id, p.idDepot)
        assertArrayEquals(d.engagement, hmac(p.cle, p.contenu))
        assertFalse(d.engagement.contentEquals(hmac(p.cle, p.contenu + 1)))
    }

    @Test fun preuveDunSignalement() {
        val x = banc()
        x.lier()
        val direct = x.a.moteur.envoyerTexte(x.b.numero, "Par SMS direct")!!
        x.attendre(20)
        assertNull("passé en direct : rien à prouver au serveur", x.b.moteur.preuve(x.dernier(x.b, x.a).id))
        assertEquals(EtatMessage.RECU, x.a.s.message(direct)!!.etat)
        x.a.issue = Issue.REFUSE
        val id = x.a.moteur.envoyerTexte(x.b.numero, "Une menace")!!
        x.attendre(60)
        x.a.moteur.confier(id)
        val d = x.a.moteur.depot(x.a.moteur.aConfier().single().id)!!
        x.relayer(d, 0 until d.aEnvoyer)
        verifierPreuve(x, d, x.dernier(x.b, x.a))
    }

    @Test fun smsRelayeFalsifie() {
        val x = banc()
        x.lier()
        x.a.issue = Issue.REFUSE
        val id = x.a.moteur.envoyerTexte(x.b.numero, "Bonjour")!!
        x.attendre(60)
        x.a.moteur.confier(id)
        val d = x.a.moteur.depot(x.a.moteur.aConfier().single().id)!!
        val o = d.fragments[0]
        for (i in o.indices) x.b.moteur.recevoir("+237655000009", Transport.UNICODE, o.copyOf().also { it[i] = (it[i] + 1).toByte() })
        assertTrue(x.b.s.messages(x.a.numero).isEmpty())
        assertTrue(x.b.s.transfertsActifs().isEmpty())
        // Renvoyé à son auteur, il ne passe pas pour un message de B.
        x.a.moteur.recevoir("+237655000009", Transport.UNICODE, o)
        assertTrue(x.a.s.messages(x.b.numero).none { it.recu })
    }

    @Test fun annulerUnMessageConfie() {
        val x = banc()
        x.lier()
        x.a.issue = Issue.REFUSE
        val id = x.a.moteur.envoyerTexte(x.b.numero, "Bonjour")!!
        x.attendre(60)
        x.a.moteur.confier(id)
        val envoi = x.a.moteur.aConfier().single()
        val d = x.a.moteur.depot(envoi.id)!!
        x.a.moteur.suivre(envoi.id, SuiviRelais.CONFIE)
        x.a.moteur.annuler(id)
        assertEquals(EtatMessage.ANNULE, x.a.s.message(id)!!.etat)
        assertArrayEquals(d.id, x.a.relaisAnnules.single())
        x.a.moteur.suivre(envoi.id, SuiviRelais.ENVOYE)
        assertEquals(EtatMessage.ANNULE, x.a.s.message(id)!!.etat)
        assertTrue("il peut être confié de nouveau", x.a.moteur.confier(id))
    }

    /** Le serveur ne remplace que les relais muets : si trop de SMS se perdent ensuite, B en demande d'autres. */
    @Test fun smsPerdusApresLeRelais() {
        val x = banc()
        x.lier()
        x.a.issue = Issue.REFUSE
        val id = x.a.moteur.envoyerTexte(x.b.numero, "Bonjour. ".repeat(100))!!
        x.attendre(60)
        x.a.moteur.confier(id)
        val envoi = x.a.moteur.aConfier().single()
        val d = x.a.moteur.depot(envoi.id)!!
        x.a.moteur.suivre(envoi.id, SuiviRelais.CONFIE)
        x.relayer(d, 0 until d.k - 2)
        val avant = x.b.envoyes
        x.attendre(9 * 60)
        assertEquals("il ne réclame pas trop tôt", avant, x.b.envoyes)
        x.attendre(2 * 60)
        val demande = x.a.moteur.aConfier().single()
        assertEquals(3, demande.objectif - demande.prochain)
        assertEquals(EtatMessage.CONFIE, x.a.s.message(id)!!.etat)
        x.relayer(d, demande.prochain until demande.objectif)
        assertEquals("Bonjour. ".repeat(100), x.dernier(x.b, x.a).texte)
    }

    @Test fun internetDAbordPuisSms() {
        val x = banc()
        x.lier()
        x.a.enLigne = true
        x.b.enLigne = true
        val avant = x.a.envoyes + x.b.envoyes
        val id = x.a.moteur.envoyerTexte(x.b.numero, "Par Internet")!!
        val t = x.a.moteur.aConfier().single()
        assertTrue(t.internet)
        val d = x.a.moteur.depot(t.id)!!
        x.a.moteur.suivre(t.id, SuiviRelais.CONFIE)
        assertEquals(EtatMessage.ATTENTE, x.a.s.message(id)!!.etat)
        x.relayer(d, 0 until d.k)
        assertArrayEquals(d.id, x.b.relaisRecus.single())
        // L'annonce de l'arrivée se perd : après une minute, le message repart en SMS, sans doublon chez B.
        x.attendre(90)
        assertEquals(1, x.b.s.messages(x.a.numero).size)
        assertEquals(EtatMessage.RECU, x.a.s.message(id)!!.etat)
        assertEquals(avant + 2, x.a.envoyes + x.b.envoyes)

        val id2 = x.a.moteur.envoyerTexte(x.b.numero, "B est déconnecté")!!
        x.a.moteur.suivre(x.a.moteur.aConfier().single().id, SuiviRelais.EXPIRE)
        x.attendre(20)
        assertEquals(EtatMessage.RECU, x.a.s.message(id2)!!.etat)
        x.a.moteur.envoyerTexte(x.b.numero, "Par Internet")
        x.a.moteur.suivre(x.a.moteur.aConfier().single().id, SuiviRelais.REFUSE)
        x.attendre(400)
        x.a.moteur.envoyerTexte(x.b.numero, "Encore")
        x.a.moteur.suivre(x.a.moteur.aConfier().single().id, SuiviRelais.RECU)
        assertEquals(EtatMessage.RECU, x.dernier(x.a, x.b).etat)
    }

    @Test fun contactBloque() {
        val x = banc()
        x.lier()
        x.b.moteur.bloquer(x.a.numero, true)
        x.a.moteur.envoyerTexte(x.b.numero, "Bonjour")
        x.attendre(30)
        x.b.moteur.recevoirOrdinaire(x.a.numero, "Bonjour")
        x.a.issue = Issue.REFUSE
        val id = x.a.moteur.envoyerTexte(x.b.numero, "Par un relais")!!
        x.attendre(60)
        x.a.moteur.confier(id)
        x.relayer(x.a.moteur.depot(x.a.moteur.aConfier().single().id)!!, 0..0)
        assertTrue(x.b.s.messages(x.a.numero).isEmpty())
        x.b.moteur.bloquer(x.a.numero, false)
        x.b.moteur.recevoirOrdinaire(x.a.numero, "Bonjour")
        assertEquals(1, x.b.s.messages(x.a.numero).size)
    }

    @Test fun nouvelleCle() {
        val x = banc()
        x.lier()
        assertNotNull(x.contactDeA().attestation)
        x.attendre(40)
        x.b.reinstaller(StockageMemoire())
        x.b.repertoire.clear()
        x.b.moteur.ouvrir(x.a.numero, "A")
        x.b.moteur.relier(x.a.numero)
        x.attendre(40)
        assertArrayEquals(x.b.cles.publique, x.contactDeA().clePublique)
        assertNull("l'ancienne attestation ne vaut plus", x.contactDeA().attestation)
    }
}
