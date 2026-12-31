package sewachat.protocole

import org.junit.Assert.*
import org.junit.Test
import sewachat.scenarios.Scenarios
import sewachat.scenarios.StockageMemoire
import kotlin.random.Random

class ScenariosMemoireTest : Scenarios() {
    override fun stockage(nom: String) = StockageMemoire()
}

class BasesTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** L'exemple de référence du dossier (section 8.4). */
    @Test fun codeDeReference() {
        val a = Cles(hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"))
        val b = Cles(hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb"))
        assertArrayEquals(hex("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"), a.publique)
        val x = CodeVerification.moitie(a.publique)
        val y = CodeVerification.moitie(b.publique)
        assertEquals("296770649800", x)
        assertEquals("479885842501", y)
        assertEquals("2967 7064 9800 4798 8584 2501", CodeVerification.code(y, x).joinToString(" "))
    }

    @Test fun reedSolomon() {
        val h = Random(3)
        repeat(300) {
            val k = h.nextInt(1, 65)
            val bloc = h.nextBytes(k * 128)
            val indices = (0 until 255).shuffled(h).take(k)
            assertArrayEquals(bloc, ReedSolomon.reconstruire(indices.associateWith { ReedSolomon.fragment(bloc, k, it) }, k))
        }
        assertNull(ReedSolomon.reconstruire(mapOf(0 to ByteArray(4)), 2))
    }

    @Test fun transportsTexte() {
        val h = Random(4)
        for (t in listOf(Transport.UNICODE, Transport.SIMPLE)) for (n in 6..t.capacite + TAILLE_ENTETE) {
            val o = h.nextBytes(n)
            val (r, d) = Transport.depuisTexte(Transport.versTexte(t, o))!!
            assertEquals(t, r)
            assertArrayEquals(o, d.copyOf(n))
            if (n == t.capacite + TAILLE_ENTETE) assertEquals(n, d.size)
        }
        assertNull(Transport.depuisTexte("Bonjour, tu vas bien ?"))
        assertNull(Transport.depuisTexte("Sw2:é"))
    }

    @Test fun nombreDeSms() {
        assertEquals(listOf(8, 17, 34, 67), Mode.entries.map { it.k + Parite.optimale(it.k, 0.03) })
    }

    @Test fun smsOrdinaires() {
        assertEquals(1, SmsOrdinaire.nombre("Où es-tu ? À bientôt".replace("À", "A").replace("ô", "o")))
        assertEquals(1, SmsOrdinaire.nombre("é".repeat(160)))
        assertEquals(2, SmsOrdinaire.nombre("é".repeat(161)))
        assertEquals("un ê fait passer à 70 caractères", 2, SmsOrdinaire.nombre("ê".repeat(71)))
        assertEquals(1, SmsOrdinaire.nombre("€".repeat(80)))
        assertEquals(2, SmsOrdinaire.nombre("€".repeat(81)))
    }

    @Test fun compteurComplet() {
        val m = Moteur(StockageMemoire(), Cles.nouvelles(), { 0 })
        assertEquals(65537L, m.completer(1, 65535))
        assertEquals(65535L, m.completer(65535, 65537))
        assertEquals(3L, m.completer(3, 0))
    }

    @Test fun lienDansLesDeuxSens() {
        val a = Cles.nouvelles()
        val b = Cles.nouvelles()
        val ab = Lien.etablir(a, b.publique)!!
        val ba = Lien.etablir(b, a.publique)!!
        val clair = "secret".toByteArray()
        val scelle = ab.sceller(TypeTrame.TXT, 9, 1, clair)
        assertArrayEquals(clair, ba.ouvrir(TypeTrame.TXT, 9, 1, scelle))
        assertNull(ba.ouvrir(TypeTrame.TXT, 10, 1, scelle))
        assertNull(ab.ouvrir(TypeTrame.TXT, 9, 1, scelle))
        assertNull(Lien.etablir(a, ByteArray(32)))
    }

    @Test fun trameIllisible() {
        assertNull(Trame.lire(ByteArray(3)))
        assertNull(Trame.lire(ByteArray(40) { -1 }))
        assertNull(Trame.lire(Trame(TypeTrame.ACK, 1, 0, 0, ByteArray(4)).octets()))
    }
}
