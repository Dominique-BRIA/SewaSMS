package sewachat.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import sewachat.protocole.*

/** Une base de la version 1.1 doit s'ouvrir sans rien perdre. */
class MigrationTest {
    private val contexte: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val nom = "migration.db"

    @Before @After fun effacer() { contexte.deleteDatabase(nom) }

    @Test fun depuisLaVersion11() {
        BaseSqlite(contexte, nom).use { b ->
            b.enregistrer(Contact("+237650000001", "Martha", EtatContact.ATTENTE, dateCle = 5, nbCles = 3))
            b.enregistrer(Contact("+237650000002", "Estelle", EtatContact.VERIFIE, clePublique = ByteArray(32) { 1 }, dateCle = 5))
            for (n in listOf("+237650000001", "+237650000002"))
                b.ajouter(Message(numero = n, recu = false, genre = Genre.TEXTE, texte = "Salut", etat = EtatMessage.ATTENTE, date = 1))
        }
        // La table des messages telle que la version 1.1 l'avait créée.
        SQLiteDatabase.openDatabase(contexte.getDatabasePath(nom).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val colonnes = "id, numero, recu, genre, texte, image, mode, mode_max, etat, nette, nb_demandes, date_demande, compteur, date, lu"
            db.execSQL("ALTER TABLE message RENAME TO recent")
            db.execSQL(
                """CREATE TABLE message(id INTEGER PRIMARY KEY AUTOINCREMENT, numero TEXT NOT NULL, recu INTEGER NOT NULL, genre TEXT NOT NULL,
                   texte TEXT NOT NULL, image TEXT, mode TEXT, mode_max TEXT, etat TEXT NOT NULL, nette TEXT NOT NULL, nb_demandes INTEGER NOT NULL,
                   date_demande INTEGER NOT NULL, compteur INTEGER NOT NULL, date INTEGER NOT NULL, lu INTEGER NOT NULL)""",
            )
            db.execSQL("INSERT INTO message($colonnes) SELECT $colonnes FROM recent")
            db.execSQL("DROP TABLE recent")
            val contact = "numero, nom, etat, date_invitation, nb_invitations, cle_publique, cle_en_attente, compteur_en_attente, date_acceptation, moitie_code, compteur_envoi, compteur_reception, taux_perte, transport"
            db.execSQL("ALTER TABLE contact RENAME TO recent")
            db.execSQL("CREATE TABLE contact AS SELECT $contact FROM recent")
            db.execSQL("DROP TABLE recent")
            db.execSQL("ALTER TABLE transfert DROP COLUMN internet")
            db.execSQL("DROP TABLE relais")
            db.execSQL("DROP TABLE envoi")
            db.version = 2
        }
        BaseSqlite(contexte, nom).use { b ->
            val retenu = b.messages("+237650000001").single()
            assertEquals(null, b.contact("+237650000002")!!.attestation)
            assertEquals(0L, b.contact("+237650000002")!!.dateAttestation)
            assertFalse(b.contact("+237650000002")!!.bloque)
            b.noter(sewachat.liaison.Envoi(5, "s", null))
            assertEquals(1, b.envois(5).size)
            assertEquals("Salut", retenu.texte)
            assertEquals("un message retenu peut être renvoyé", EtatMessage.NON_ENVOYE, retenu.etat)
            assertFalse(retenu.clair)
            assertEquals(Changement.AUCUN, retenu.changement)
            assertEquals(0, retenu.duree)
            assertEquals(EtatMessage.ATTENTE, b.messages("+237650000002").single().etat)
            // Un SMS repris du téléphone se range à sa date, avant les messages déjà là.
            b.ajouter(Message(numero = "+237650000001", recu = true, genre = Genre.TEXTE, texte = "Ancien", etat = EtatMessage.ARRIVE, date = 0, clair = true))
            assertEquals(listOf("Ancien", "Salut"), b.messages("+237650000001").map { it.texte })
            assertEquals("Salut", b.derniersMessages().single { it.numero == "+237650000001" }.texte)
        }
    }
}
