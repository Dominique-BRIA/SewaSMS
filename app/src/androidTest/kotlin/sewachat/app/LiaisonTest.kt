package sewachat.app

import android.graphics.BitmapFactory
import android.os.Process
import android.os.SystemClock
import android.telephony.SmsMessage
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import sewachat.codec.Codec
import sewachat.codec.CodecVoix
import sewachat.protocole.*
import sewachat.transport.EmetteurSms
import java.io.ByteArrayOutputStream

/**
 * Deux téléphones virtuels s'écrivent par de vrais SMS. Lancé par scripts/essais-liaison.sh :
 * chaque téléphone reçoit son numéro et celui de l'autre en paramètres.
 */
class LiaisonTest {
    private val parametres = InstrumentationRegistry.getArguments()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as App
    private val autre get() = parametres.getString("autre")!!

    @Before fun seulementADeux() {
        assumeTrue(parametres.getString("autre") != null)
        val moi = parametres.getString("moi")!!
        EmetteurSms.temoin = { Log.i("Relais", livraison(it, moi)) }
    }

    @After fun terminer() {
        EmetteurSms.temoin = null
    }

    /** Le SMS confié au réseau, tel que le modem du destinataire le recevrait : seul l'en-tête change. */
    private fun livraison(sms: SmsSortant, moi: String): String {
        val p = (if (sms.texte != null) SmsMessage.getSubmitPdu(null, sms.numero, sms.texte, false)
        else if (sms.transport == Transport.BINAIRE) SmsMessage.getSubmitPdu(null, sms.numero, Transport.PORT, sms.octets, false)
        else SmsMessage.getSubmitPdu(null, sms.numero, Transport.versTexte(sms.transport, sms.octets), false)).encodedMessage
        check(p[0].toInt() and 0x18 == 0) { "durée de validité inattendue" }
        val suite = 4 + (p[2] + 1) / 2
        val o = ByteArrayOutputStream()
        o.write(0)
        o.write(p[0].toInt() and 0x40 or 0x04)
        val chiffres = moi.removePrefix("+")
        o.write(chiffres.length)
        o.write(0x91)
        chiffres.padEnd((chiffres.length + 1) / 2 * 2, 'F').chunked(2).forEach { o.write(it.reversed().toInt(16)) }
        o.write(p, suite, 2)
        o.write(byteArrayOf(0x62, 0x21, 0x92.toByte(), 0x21, 0, 0, 0))
        o.write(p, suite + 2, p.size - suite - 2)
        return o.toByteArray().joinToString("") { "%02X".format(it) }
    }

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

    @Test fun ecrivain() {
        app.moteur.ouvrir(autre, "B")
        val premier = app.moteur.envoyerTexte(autre, "Premier message")!!
        // Un SMS ordinaire, sans rien attendre de l'autre téléphone.
        exiger("premier message envoyé", 60) { etat(premier) == EtatMessage.ENVOYE }
        exiger("téléphones reliés", 120) { app.base.contact(autre)!!.peutEcrire }
        Log.i("Liaison", "reliés par ${app.base.contact(autre)!!.transport}")
        var dernier = 0L
        for (t in Transport.entries) {
            app.moteur.choisirTransport(autre, t)
            val id = app.moteur.envoyerTexte(autre, "Bonjour par $t, à bientôt")!!
            exiger("texte $t reçu", 60) { etat(id) == EtatMessage.RECU }
            dernier = id
        }
        app.moteur.choisirTransport(autre, Transport.BINAIRE)
        val photo = InstrumentationRegistry.getInstrumentation().context.assets.open("perroquets.png").use { BitmapFactory.decodeStream(it) }
        val octets = Codec.encoder(photo, app.moteur.budget(app.base.contact(autre)!!, Mode.APERCU))!!
        val id = app.moteur.envoyerImage(autre, octets, Mode.APERCU, Mode.NORMALE)!!
        app.photos.garderOriginal(id, photo)
        exiger("aperçu reçu", 120) { etat(id) == EtatMessage.RECU }
        exiger("version nette reçue", 300) { app.base.transfertsDuMessage(id).any { it.reponse && it.etat == EtatTransfert.TERMINE } }
        app.moteur.corriger(dernier, "Texte corrigé")
        exiger("texte modifié", 60) { app.base.message(dernier)!!.changement == Changement.MODIFIE }
        app.moteur.supprimerPourTous(id)
        exiger("photo supprimée", 60) { app.base.message(id)!!.changement == Changement.SUPPRIME }
        val contact = app.base.contact(autre)!!
        val voix = CodecVoix.encoder(voixDEssai(6), QualiteVoix.NORMALE.q, contact.transport.capacite, Moteur.SURCOUT, app.moteur.budget(contact, Mode.DETAILLEE))!!
        Log.i("Liaison", "voix de 6 s : ${app.moteur.nbSmsVoix(contact, voix.size)} SMS")
        val vocal = app.moteur.envoyerVoix(autre, voix)!!
        exiger("message vocal reçu", 180) { etat(vocal) == EtatMessage.RECU }
        val mesure = app.moteur.mesurer(autre, 5)!!
        exiger("bilan reçu", 420) { app.base.mesures().first { it.id == mesure }.etat == EtatMesure.TERMINEE }
        val bilan = app.base.mesures().first { it.id == mesure }.bilan!!
        Log.i("Liaison", "bilan ${bilan.lignes}")
        assertNotNull(app.codeSync(autre))
        Log.i("Liaison", "CODE ${app.codeSync(autre)}")
    }

    /** Le second téléphone n'accepte rien : il est relié et reçoit, sans aucun geste. */
    @Test fun lecteur() {
        exiger("quatre textes", 660) { recus().count { it.genre == Genre.TEXTE } == 4 }
        assertEquals(listOf("Premier message") + Transport.entries.map { "Bonjour par $it, à bientôt" }, recus().map { it.texte })
        exiger("aperçu", 180) { recus().any { it.genre == Genre.IMAGE } }
        val m = recus().last()
        assertEquals(Mode.NORMALE, m.modeMax)
        assertNotNull(app.photos.lire(m.image!!))
        app.moteur.demanderNette(m.id)
        exiger("version nette", 300) { app.base.message(m.id)!!.nette == EtatNette.OBTENUE }
        val nette = app.base.message(m.id)!!
        assertEquals(Mode.NORMALE, nette.mode)
        assertTrue(app.photos.lire(nette.image!!)!!.width >= 384)
        exiger("texte modifié", 120) { recus().any { it.texte == "Texte corrigé" && it.changement == Changement.MODIFIE } }
        exiger("photo supprimée", 60) { app.base.message(m.id)!!.changement == Changement.SUPPRIME }
        exiger("message vocal", 180) { recus().any { it.genre == Genre.VOIX } }
        val vocal = recus().last { it.genre == Genre.VOIX }
        assertTrue("durée ${vocal.duree}", vocal.duree in 5000..7000)
        assertNotNull(app.vocaux.lire(vocal.image!!))
        exiger("mesure terminée", 420) { app.base.mesures().any { it.etat == EtatMesure.TERMINEE } && app.base.controles().isEmpty() }
        Log.i("Liaison", "CODE ${app.codeSync(autre)}")
    }

    /** Envoie un texte pendant que l'application de l'autre téléphone est arrêtée. */
    @Test fun ecrireAuTelephoneEndormi() {
        val id = app.moteur.envoyerTexte(autre, "Réveil")!!
        exiger("texte envoyé", 60) { etat(id) == EtatMessage.EN_COURS }
        Thread.sleep(3000)
    }

    /** Lancé ensuite sur l'autre téléphone : le texte doit déjà être là, et l'accusé déjà parti. */
    @Test fun recuPendantLeSommeil() {
        val demarrage = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
        val m = recus().last()
        assertEquals("Réveil", m.texte)
        assertTrue("reçu avant ce démarrage", m.date < demarrage)
        assertTrue("accusé de réception envoyé", app.base.controles().isEmpty())
    }

    private fun App.codeSync(n: String) = kotlinx.coroutines.runBlocking { codeVerification(n) }
}
