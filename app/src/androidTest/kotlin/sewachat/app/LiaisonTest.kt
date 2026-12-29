package sewachat.app

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import sewachat.codec.Codec
import sewachat.protocole.*

/**
 * Deux téléphones virtuels s'écrivent par de vrais SMS. Lancé par scripts/essais-liaison.sh :
 * chaque téléphone reçoit son rôle et le numéro de l'autre en paramètres.
 */
class LiaisonTest {
    private val parametres = InstrumentationRegistry.getArguments()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as App
    private val autre get() = parametres.getString("autre")!!

    @Before fun seulementADeux() = assumeTrue(parametres.getString("autre") != null)

    private fun attendre(quoi: String, secondes: Int, condition: () -> Boolean): Boolean {
        val fin = System.currentTimeMillis() + secondes * 1000L
        while (System.currentTimeMillis() < fin) {
            if (condition()) {
                Log.i("Liaison", "$quoi : fait")
                return true
            }
            Thread.sleep(500)
        }
        Log.i("Liaison", "$quoi : délai dépassé")
        return false
    }

    private fun exiger(quoi: String, secondes: Int, condition: () -> Boolean) = assertTrue(quoi, attendre(quoi, secondes, condition))
    private fun etat(id: Long) = app.base.message(id)!!.etat
    private fun recus() = app.base.messages(autre).filter { it.recu }

    @Test fun inviteur() {
        // L'autre téléphone finit peut-être de démarrer : jusqu'à trois invitations, chacune par un mode différent.
        assertTrue("invitation acceptée", (1..3).any {
            app.moteur.inviter(autre, "B")
            attendre("invitation $it", 60) { app.base.contact(autre)!!.peutEcrire }
        })
        Log.i("Liaison", "invitation reçue par ${app.base.contact(autre)!!.transport}")
        for (t in Transport.entries) {
            app.moteur.choisirTransport(autre, t)
            val id = app.moteur.envoyerTexte(autre, "Bonjour par $t, à bientôt")!!
            exiger("texte $t reçu", 60) { etat(id) == EtatMessage.RECU }
        }
        app.moteur.choisirTransport(autre, Transport.BINAIRE)
        val photo = InstrumentationRegistry.getInstrumentation().context.assets.open("perroquets.png").use { BitmapFactory.decodeStream(it) }
        val octets = Codec.encoder(photo, app.moteur.budget(app.base.contact(autre)!!, Mode.APERCU))!!
        val id = app.moteur.envoyerImage(autre, octets, Mode.APERCU, Mode.NORMALE)!!
        app.photos.garderOriginal(id, photo)
        exiger("aperçu reçu", 120) { etat(id) == EtatMessage.RECU }
        exiger("version nette reçue", 300) { app.base.transfertsDuMessage(id).any { it.reponse && it.etat == EtatTransfert.TERMINE } }
        val mesure = app.moteur.mesurer(autre, 5)!!
        exiger("bilan reçu", 420) { app.base.mesures().first { it.id == mesure }.etat == EtatMesure.TERMINEE }
        val bilan = app.base.mesures().first { it.id == mesure }.bilan!!
        Log.i("Liaison", "bilan ${bilan.lignes}")
        assertNotNull(app.codeSync(autre))
        Log.i("Liaison", "CODE ${app.codeSync(autre)}")
    }

    @Test fun invite() {
        exiger("invitation arrivée", 240) { app.base.contact(autre)?.etat == EtatContact.INVITANT }
        app.moteur.accepter(autre)
        exiger("trois textes", 240) { recus().count { it.genre == Genre.TEXTE } == 3 }
        assertEquals(Transport.entries.map { "Bonjour par $it, à bientôt" }, recus().map { it.texte })
        exiger("aperçu", 180) { recus().any { it.genre == Genre.IMAGE } }
        val m = recus().last()
        assertEquals(Mode.NORMALE, m.modeMax)
        assertNotNull(app.photos.lire(m.image!!))
        app.moteur.demanderNette(m.id)
        exiger("version nette", 300) { app.base.message(m.id)!!.nette == EtatNette.OBTENUE }
        val nette = app.base.message(m.id)!!
        assertEquals(Mode.NORMALE, nette.mode)
        assertTrue(app.photos.lire(nette.image!!)!!.width >= 384)
        exiger("mesure terminée", 420) { app.base.mesures().any { it.etat == EtatMesure.TERMINEE } && app.base.controles().isEmpty() }
        Log.i("Liaison", "CODE ${app.codeSync(autre)}")
    }

    /** Lancé seul, une fois l'application de l'autre téléphone arrêtée : elle doit se réveiller et répondre. */
    @Test fun autreEndormi() {
        val id = app.moteur.envoyerTexte(autre, "Réveil")!!
        exiger("texte reçu, application fermée", 120) { etat(id) == EtatMessage.RECU }
    }

    private fun App.codeSync(n: String) = kotlinx.coroutines.runBlocking { codeVerification(n) }
}
