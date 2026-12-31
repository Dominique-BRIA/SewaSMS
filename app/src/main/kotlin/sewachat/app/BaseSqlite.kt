package sewachat.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import sewachat.liaison.EtatTache
import sewachat.liaison.Registre
import sewachat.liaison.TacheRelais
import sewachat.protocole.*
import java.io.File
import java.util.UUID

/** La base du téléphone. [nom] null : base en mémoire, pour les essais. */
class BaseSqlite(contexte: Context, nom: String? = "sewachat.db") : SQLiteOpenHelper(contexte, nom, null, 7), Stockage, Registre {
    private val dossier = File(contexte.filesDir, if (nom == null) "images-essai" else "images").apply { mkdirs() }
    private val db by lazy { writableDatabase }

    override fun onCreate(db: SQLiteDatabase) {
        listOf(
            """CREATE TABLE contact(numero TEXT PRIMARY KEY, nom TEXT NOT NULL, etat TEXT NOT NULL, date_invitation INTEGER NOT NULL,
               nb_invitations INTEGER NOT NULL, cle_publique BLOB, cle_en_attente BLOB, compteur_en_attente INTEGER NOT NULL,
               date_acceptation INTEGER NOT NULL, moitie_code TEXT, compteur_envoi INTEGER NOT NULL, compteur_reception INTEGER NOT NULL,
               taux_perte REAL NOT NULL, transport TEXT NOT NULL, attestation BLOB, date_attestation INTEGER NOT NULL DEFAULT 0,
               bloque INTEGER NOT NULL DEFAULT 0)""",
            """CREATE TABLE message(id INTEGER PRIMARY KEY AUTOINCREMENT, numero TEXT NOT NULL, recu INTEGER NOT NULL, genre TEXT NOT NULL,
               texte TEXT NOT NULL, image TEXT, mode TEXT, mode_max TEXT, etat TEXT NOT NULL, nette TEXT NOT NULL, nb_demandes INTEGER NOT NULL,
               date_demande INTEGER NOT NULL, compteur INTEGER NOT NULL, date INTEGER NOT NULL, lu INTEGER NOT NULL,
               clair INTEGER NOT NULL DEFAULT 0, changement TEXT NOT NULL DEFAULT 'AUCUN',
               duree INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX message_date ON message(numero, date, id)",
            """CREATE TABLE transfert(id INTEGER PRIMARY KEY AUTOINCREMENT, numero TEXT NOT NULL, id_message INTEGER, sortant INTEGER NOT NULL,
               type TEXT NOT NULL, reponse INTEGER NOT NULL, compteur INTEGER NOT NULL, k INTEGER NOT NULL, taille INTEGER NOT NULL,
               transport TEXT NOT NULL, etat TEXT NOT NULL, bloc BLOB, prochain INTEGER NOT NULL, objectif INTEGER NOT NULL,
               nb_relances INTEGER NOT NULL, derniere_requete INTEGER NOT NULL, refus INTEGER NOT NULL, recus INTEGER NOT NULL,
               rang_max INTEGER NOT NULL, echeance INTEGER NOT NULL, date INTEGER NOT NULL, derniere_activite INTEGER NOT NULL,
               internet INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX transfert_compteur ON transfert(numero, sortant, compteur)",
            "CREATE INDEX transfert_etat ON transfert(etat)",
            "CREATE INDEX transfert_message ON transfert(id_message)",
            "CREATE TABLE fragment(id_transfert INTEGER NOT NULL, idx INTEGER NOT NULL, donnees BLOB NOT NULL, PRIMARY KEY(id_transfert, idx))",
            "CREATE TABLE controle(id INTEGER PRIMARY KEY AUTOINCREMENT, numero TEXT NOT NULL, transport TEXT NOT NULL, octets BLOB NOT NULL, refus INTEGER NOT NULL)",
            """CREATE TABLE mesure(id INTEGER PRIMARY KEY AUTOINCREMENT, numero TEXT NOT NULL, sortant INTEGER NOT NULL, tid INTEGER NOT NULL,
               par_mode INTEGER NOT NULL, etat TEXT NOT NULL, prochain INTEGER NOT NULL, refus INTEGER NOT NULL, duree_envoi INTEGER NOT NULL,
               bilan BLOB, echeance INTEGER NOT NULL, date INTEGER NOT NULL)""",
            """CREATE TABLE releve(id_mesure INTEGER NOT NULL, transport TEXT NOT NULL, rang INTEGER NOT NULL, envoi INTEGER NOT NULL,
               reception INTEGER NOT NULL, intact INTEGER NOT NULL, PRIMARY KEY(id_mesure, transport, rang))""",
        ).forEach { db.execSQL(it) }
        creerEntraide(db)
    }

    /** Les SMS à envoyer pour les autres, et la date de chaque SMS envoyé, sans numéro lisible. */
    private fun creerEntraide(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE relais(id INTEGER PRIMARY KEY, sim TEXT NOT NULL, numero TEXT NOT NULL, sms BLOB NOT NULL, limite INTEGER NOT NULL, etat TEXT NOT NULL)")
        db.execSQL("CREATE TABLE envoi(date INTEGER NOT NULL, sim TEXT NOT NULL, aide TEXT)")
        db.execSQL("CREATE INDEX envoi_date ON envoi(date)")
    }

    override fun onUpgrade(db: SQLiteDatabase, de: Int, vers: Int) {
        // Version 1.0 : les invitations sans suite deviennent des contacts ordinaires, reliés au premier message.
        if (de < 2) db.execSQL("UPDATE contact SET etat='NOUVEAU', nb_invitations=0, cle_en_attente=NULL WHERE etat IN ('INVITE', 'INVITANT')")
        if (de < 3) {
            db.execSQL("ALTER TABLE message ADD COLUMN clair INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE message ADD COLUMN changement TEXT NOT NULL DEFAULT 'AUCUN'")
            // La version 1.1 retenait les messages jusqu'à la réponse de l'autre téléphone. L'utilisateur choisit lesquels envoyer maintenant.
            db.execSQL(
                """UPDATE message SET etat='NON_ENVOYE' WHERE recu=0 AND etat='ATTENTE' AND numero IN (SELECT numero FROM contact WHERE etat IN ('NOUVEAU', 'ATTENTE'))
                   AND id NOT IN (SELECT id_message FROM transfert WHERE id_message IS NOT NULL)""",
            )
        }
        if (de < 4) db.execSQL("ALTER TABLE message ADD COLUMN duree INTEGER NOT NULL DEFAULT 0")
        // Les SMS repris du téléphone sont plus anciens que ceux déjà affichés : l'ordre est celui des dates.
        if (de < 5) {
            db.execSQL("DROP INDEX IF EXISTS message_numero")
            db.execSQL("CREATE INDEX IF NOT EXISTS message_date ON message(numero, date, id)")
        }
        if (de < 6) {
            db.execSQL("ALTER TABLE contact ADD COLUMN attestation BLOB")
            db.execSQL("ALTER TABLE contact ADD COLUMN date_attestation INTEGER NOT NULL DEFAULT 0")
        }
        if (de < 7) {
            db.execSQL("ALTER TABLE contact ADD COLUMN bloque INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE transfert ADD COLUMN internet INTEGER NOT NULL DEFAULT 0")
            creerEntraide(db)
        }
    }

    override fun <T> transaction(bloc: () -> T): T {
        db.beginTransaction()
        try {
            return bloc().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    // ------------------------------------------------------------------ Outils

    private fun <T> lire(sql: String, vararg args: Any, f: Cursor.() -> T): List<T> =
        db.rawQuery(sql, args.map { if (it is Boolean) (if (it) "1" else "0") else it.toString() }.toTypedArray()).use { c ->
            ArrayList<T>(c.count).also { while (c.moveToNext()) it += c.f() }
        }

    private fun Cursor.i(n: String) = getColumnIndexOrThrow(n)
    private fun Cursor.texte(n: String): String = getString(i(n))
    private fun Cursor.texteOuNul(n: String): String? = getString(i(n))
    private fun Cursor.long(n: String) = getLong(i(n))
    private fun Cursor.entier(n: String) = getInt(i(n))
    private fun Cursor.oui(n: String) = getInt(i(n)) != 0
    private fun Cursor.blob(n: String): ByteArray? = getBlob(i(n))
    private inline fun <reified E : Enum<E>> Cursor.enumeration(n: String) = enumValueOf<E>(texte(n))
    private inline fun <reified E : Enum<E>> Cursor.enumerationOuNul(n: String) = texteOuNul(n)?.let { enumValueOf<E>(it) }

    private fun valeurs(vararg v: Pair<String, Any?>) = ContentValues(v.size).apply {
        for ((n, x) in v) when (x) {
            null -> putNull(n)
            is String -> put(n, x)
            is Long -> put(n, x)
            is Int -> put(n, x)
            is Double -> put(n, x)
            is Boolean -> put(n, x)
            is ByteArray -> put(n, x)
            is Enum<*> -> put(n, x.name)
            else -> error("Type non prévu pour $n")
        }
    }

    // ------------------------------------------------------------------ Contacts

    private val versContact: Cursor.() -> Contact = {
        Contact(
            texte("numero"), texte("nom"), enumeration("etat"), long("date_invitation"), entier("nb_invitations"), blob("cle_publique"),
            blob("cle_en_attente"), long("compteur_en_attente"), long("date_acceptation"), texteOuNul("moitie_code"), long("compteur_envoi"),
            long("compteur_reception"), getDouble(i("taux_perte")), enumeration("transport"), blob("attestation"), long("date_attestation"), oui("bloque"),
        )
    }

    override fun contact(numero: String) = lire("SELECT * FROM contact WHERE numero=?", numero, f = versContact).firstOrNull()
    override fun contacts() = lire("SELECT * FROM contact", f = versContact)

    override fun enregistrer(c: Contact) {
        db.insertWithOnConflict(
            "contact", null,
            valeurs(
                "numero" to c.numero, "nom" to c.nom, "etat" to c.etat, "date_invitation" to c.dateCle, "nb_invitations" to c.nbCles,
                "cle_publique" to c.clePublique, "cle_en_attente" to c.cleEnAttente, "compteur_en_attente" to c.compteurEnAttente,
                "date_acceptation" to c.dateLiaison, "moitie_code" to c.moitieCode, "compteur_envoi" to c.compteurEnvoi,
                "compteur_reception" to c.compteurReception, "taux_perte" to c.tauxPerte, "transport" to c.transport, "attestation" to c.attestation, "date_attestation" to c.dateAttestation,
                "bloque" to c.bloque,
            ),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun supprimerContact(numero: String) { db.delete("contact", "numero=?", arrayOf(numero)) }

    // ------------------------------------------------------------------ Messages

    private val versMessage: Cursor.() -> Message = {
        Message(
            long("id"), texte("numero"), oui("recu"), enumeration("genre"), texte("texte"), texteOuNul("image"), enumerationOuNul<Mode>("mode"),
            enumerationOuNul<Mode>("mode_max"), enumeration("etat"), enumeration("nette"), entier("nb_demandes"), long("date_demande"),
            long("compteur"), long("date"), oui("lu"), oui("clair"), enumeration("changement"), entier("duree"),
        )
    }

    private fun valeurs(m: Message) = valeurs(
        "numero" to m.numero, "recu" to m.recu, "genre" to m.genre, "texte" to m.texte, "image" to m.image, "mode" to m.mode, "mode_max" to m.modeMax,
        "etat" to m.etat, "nette" to m.nette, "nb_demandes" to m.nbDemandes, "date_demande" to m.dateDemande, "compteur" to m.compteur,
        "date" to m.date, "lu" to m.lu, "clair" to m.clair, "changement" to m.changement, "duree" to m.duree,
    )

    override fun message(id: Long) = lire("SELECT * FROM message WHERE id=?", id, f = versMessage).firstOrNull()
    override fun messages(numero: String) = lire("SELECT * FROM message WHERE numero=? ORDER BY date, id", numero, f = versMessage)
    fun derniersMessages() = lire(
        "SELECT * FROM message WHERE id IN (SELECT (SELECT id FROM message WHERE numero=n.numero ORDER BY date DESC, id DESC LIMIT 1) FROM (SELECT DISTINCT numero FROM message) n)",
        f = versMessage,
    )
    fun nonLus(): Map<String, Int> =
        lire("SELECT numero, COUNT(*) AS n FROM message WHERE lu=0 GROUP BY numero") { texte("numero") to entier("n") }.toMap()
    fun chercher(texte: String): List<Message> =
        lire("SELECT * FROM message WHERE texte LIKE ? ESCAPE '\\' ORDER BY date DESC, id DESC LIMIT 50", "%" + texte.replace(Regex("([\\\\%_])"), "\\\\$1") + "%", f = versMessage)

    override fun ajouter(m: Message) = db.insertOrThrow("message", null, valeurs(m))
    override fun modifier(m: Message) { db.update("message", valeurs(m), "id=?", arrayOf(m.id.toString())) }

    override fun supprimerMessages(numero: String) {
        messages(numero).forEach { effacerImage(it) }
        db.delete("message", "numero=?", arrayOf(numero))
    }

    override fun supprimerMessage(id: Long) {
        message(id)?.let { effacerImage(it) }
        db.delete("message", "id=?", arrayOf(id.toString()))
    }

    override fun effacerImage(m: Message) {
        m.image?.let { File(dossier, it).delete() }
        original(m.id).delete()
    }

    // ------------------------------------------------------------------ Transferts

    private val versTransfert: Cursor.() -> Transfert = {
        Transfert(
            long("id"), texte("numero"), if (isNull(i("id_message"))) null else long("id_message"), oui("sortant"), enumeration("type"), oui("reponse"),
            long("compteur"), entier("k"), entier("taille"), enumeration("transport"), enumeration("etat"), blob("bloc"), entier("prochain"),
            entier("objectif"), entier("nb_relances"), entier("derniere_requete"), entier("refus"), entier("recus"), entier("rang_max"),
            long("echeance"), long("date"), long("derniere_activite"), oui("internet"),
        )
    }

    private fun valeurs(t: Transfert) = valeurs(
        "numero" to t.numero, "id_message" to t.idMessage, "sortant" to t.sortant, "type" to t.type, "reponse" to t.reponse, "compteur" to t.compteur,
        "k" to t.k, "taille" to t.taille, "transport" to t.transport, "etat" to t.etat, "bloc" to t.bloc, "prochain" to t.prochain,
        "objectif" to t.objectif, "nb_relances" to t.nbRelances, "derniere_requete" to t.derniereRequete, "refus" to t.refus, "recus" to t.recus,
        "rang_max" to t.rangMax, "echeance" to t.echeance, "date" to t.date, "derniere_activite" to t.derniereActivite,
        "internet" to t.internet,
    )

    override fun transfert(id: Long) = lire("SELECT * FROM transfert WHERE id=?", id, f = versTransfert).firstOrNull()
    override fun transfert(numero: String, sortant: Boolean, compteur: Long) =
        lire("SELECT * FROM transfert WHERE numero=? AND sortant=? AND compteur=?", numero, sortant, compteur, f = versTransfert).firstOrNull()
    override fun transfertsActifs() =
        lire("SELECT * FROM transfert WHERE etat IN ('A_PREPARER','ENVOI','ATTENTE','RECEPTION') ORDER BY id", f = versTransfert)
    override fun transfertsDuMessage(idMessage: Long) = lire("SELECT * FROM transfert WHERE id_message=? ORDER BY id", idMessage, f = versTransfert)
    override fun transfertsDuContact(numero: String) = lire("SELECT * FROM transfert WHERE numero=? ORDER BY id", numero, f = versTransfert)
    override fun ajouter(t: Transfert) = db.insertOrThrow("transfert", null, valeurs(t))
    override fun modifier(t: Transfert) { db.update("transfert", valeurs(t), "id=?", arrayOf(t.id.toString())) }
    override fun supprimerTransferts(numero: String) { db.delete("transfert", "numero=?", arrayOf(numero)) }

    override fun ajouterFragment(idTransfert: Long, idx: Int, donnees: ByteArray) = db.insertWithOnConflict(
        "fragment", null, valeurs("id_transfert" to idTransfert, "idx" to idx, "donnees" to donnees), SQLiteDatabase.CONFLICT_IGNORE,
    ) != -1L

    override fun fragments(idTransfert: Long) =
        lire("SELECT * FROM fragment WHERE id_transfert=?", idTransfert) { entier("idx") to blob("donnees")!! }.toMap()
    override fun effacerFragments(idTransfert: Long) { db.delete("fragment", "id_transfert=?", arrayOf(idTransfert.toString())) }

    // ------------------------------------------------------------------ Contrôles et mesures

    override fun controles() = lire("SELECT * FROM controle ORDER BY id") {
        Controle(long("id"), texte("numero"), enumeration("transport"), blob("octets")!!, entier("refus"))
    }
    private fun valeurs(c: Controle) = valeurs("numero" to c.numero, "transport" to c.transport, "octets" to c.octets, "refus" to c.refus)
    override fun ajouter(c: Controle) { db.insertOrThrow("controle", null, valeurs(c)) }
    override fun modifier(c: Controle) { db.update("controle", valeurs(c), "id=?", arrayOf(c.id.toString())) }
    override fun supprimerControle(id: Long) { db.delete("controle", "id=?", arrayOf(id.toString())) }

    override fun mesures() = lire("SELECT * FROM mesure ORDER BY id DESC") {
        Mesure(
            long("id"), texte("numero"), oui("sortant"), entier("tid"), entier("par_mode"), enumeration("etat"), entier("prochain"), entier("refus"),
            long("duree_envoi"), blob("bilan")?.let { Bilan.lire(it) }, long("echeance"), long("date"),
        )
    }
    private fun valeurs(m: Mesure) = valeurs(
        "numero" to m.numero, "sortant" to m.sortant, "tid" to m.tid, "par_mode" to m.parMode, "etat" to m.etat, "prochain" to m.prochain,
        "refus" to m.refus, "duree_envoi" to m.dureeEnvoi, "bilan" to m.bilan?.octets(), "echeance" to m.echeance, "date" to m.date,
    )
    override fun ajouter(m: Mesure) = db.insertOrThrow("mesure", null, valeurs(m))
    override fun modifier(m: Mesure) { db.update("mesure", valeurs(m), "id=?", arrayOf(m.id.toString())) }

    override fun ajouterReleve(idMesure: Long, r: Releve) = db.insertWithOnConflict(
        "releve", null,
        valeurs("id_mesure" to idMesure, "transport" to r.transport, "rang" to r.rang, "envoi" to r.envoi, "reception" to r.reception, "intact" to r.intact),
        SQLiteDatabase.CONFLICT_IGNORE,
    ) != -1L

    override fun releves(idMesure: Long) = lire("SELECT * FROM releve WHERE id_mesure=?", idMesure) {
        Releve(enumeration("transport"), entier("rang"), long("envoi"), long("reception"), oui("intact"))
    }

    // ------------------------------------------------------------------ Entraide

    override fun taches() = lire("SELECT * FROM relais ORDER BY id") {
        TacheRelais(long("id"), texte("sim"), texte("numero"), blob("sms")!!, long("limite"), enumeration<EtatTache>("etat"))
    }
    private fun valeurs(t: TacheRelais) = valeurs("id" to t.id, "sim" to t.sim, "numero" to t.numero, "sms" to t.sms, "limite" to t.limite, "etat" to t.etat)
    override fun ajouter(t: TacheRelais) { db.insertWithOnConflict("relais", null, valeurs(t), SQLiteDatabase.CONFLICT_IGNORE) }
    override fun modifier(t: TacheRelais) { db.update("relais", valeurs(t), "id=?", arrayOf(t.id.toString())) }
    override fun supprimerTaches(ids: List<Long>) { for (id in ids) db.delete("relais", "id=?", arrayOf(id.toString())) }

    override fun noter(e: sewachat.liaison.Envoi) { db.insertOrThrow("envoi", null, valeurs("date" to e.date, "sim" to e.sim, "aide" to e.aide)) }
    override fun envois(depuis: Long) = lire("SELECT * FROM envoi WHERE date>=? ORDER BY date", depuis) { sewachat.liaison.Envoi(long("date"), texte("sim"), texteOuNul("aide")) }
    fun purgerEnvois(avant: Long) { db.delete("envoi", "date<?", arrayOf(avant.toString())) }

    // ------------------------------------------------------------------ Images

    override fun ecrireImage(octets: ByteArray): String {
        val nom = UUID.randomUUID().toString()
        File(dossier, nom).writeBytes(octets)
        return nom
    }

    override fun lireImage(nom: String): ByteArray? = File(dossier, nom).takeIf { it.exists() }?.readBytes()

    /** La photo gardée 7 jours chez l'expéditeur, pour préparer la version nette. */
    fun original(idMessage: Long) = File(dossier, "original-$idMessage.jpg")

    fun purgerOriginaux(avant: Long) {
        dossier.listFiles { f -> f.name.startsWith("original-") && f.lastModified() < avant }?.forEach { it.delete() }
    }
}
