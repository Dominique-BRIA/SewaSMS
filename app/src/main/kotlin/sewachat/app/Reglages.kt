package sewachat.app

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import sewachat.protocole.Cles
import sewachat.protocole.Mode
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Theme(val libelle: String) { TELEPHONE("Comme le téléphone"), CLAIR("Clair"), SOMBRE("Sombre") }

/** [q] : le réglage du codec ; [octetsParSeconde] : la taille moyenne mesurée, pour estimer le coût pendant l'enregistrement. */
enum class QualiteVoix(val libelle: String, val q: Int, val octetsParSeconde: Int) { NORMALE("Normale", 3, 175), ECONOMIQUE("Économique", 5, 125) }

data class Choix(val qualite: Mode, val nette: Boolean, val theme: Theme, val texteNotifie: Boolean, val voix: QualiteVoix)

class Reglages(contexte: Context) {
    private val p: SharedPreferences = contexte.getSharedPreferences("reglages", Context.MODE_PRIVATE)

    val choix = MutableStateFlow(
        Choix(
            Mode.entries.firstOrNull { it.name == p.getString("qualite", null) } ?: Mode.APERCU,
            p.getBoolean("nette", true),
            Theme.entries.firstOrNull { it.name == p.getString("theme", null) } ?: Theme.TELEPHONE,
            p.getBoolean("texte_notifie", false),
            QualiteVoix.entries.firstOrNull { it.name == p.getString("voix", null) } ?: QualiteVoix.NORMALE,
        ),
    )

    fun changer(f: (Choix) -> Choix) {
        val c = f(choix.value)
        choix.value = c
        p.edit().putString("qualite", c.qualite.name).putBoolean("nette", c.nette).putString("theme", c.theme.name)
            .putBoolean("texte_notifie", c.texteNotifie).putString("voix", c.voix.name).apply()
    }

    var maMoitie: String?
        get() = p.getString("ma_moitie", null)
        set(v) = p.edit().putString("ma_moitie", v).apply()

    /** Les SMS du téléphone ont été repris depuis que SewaSMS est l'application par défaut. */
    var smsRepris: Boolean
        get() = p.getBoolean("sms_repris", false)
        set(v) = p.edit().putBoolean("sms_repris", v).apply()

    /** Dernier « Plus tard » à la proposition de devenir l'application SMS du téléphone. */
    var propositionReportee: Long
        get() = p.getLong("proposition_reportee", 0)
        set(v) = p.edit().putLong("proposition_reportee", v).apply()

    var performances: String?
        get() = p.getString("performances", null)
        set(v) = p.edit().putString("performances", v).apply()

    /** La clé privée du téléphone, elle-même chiffrée par une clé qui ne quitte pas la puce de sécurité. */
    fun cles(): Cles {
        p.getString("cle", null)?.let { s ->
            val o = Base64.decode(s, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, coffre(), GCMParameterSpec(128, o, 0, 12))
            return Cles(c.doFinal(o, 12, o.size - 12))
        }
        val k = Cles.nouvelles()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, coffre())
        check(p.edit().putString("cle", Base64.encodeToString(c.iv + c.doFinal(k.privee), Base64.NO_WRAP)).commit())
        return k
    }

    private fun coffre(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
            generateKey()
        }
    }

    private companion object { const val ALIAS = "sewachat" }
}
