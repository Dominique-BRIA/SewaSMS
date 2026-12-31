package sewachat.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.Locale

data class Fiche(val numero: String, val nom: String)

/** Les contacts du téléphone, et la forme internationale des numéros. */
class Repertoire(private val contexte: Context) {
    val autorise get() = contexte.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private val pays: String
        get() {
            val t = contexte.getSystemService(TelephonyManager::class.java)
            return listOf(t.simCountryIso, t.networkCountryIso, Locale.getDefault().country, "CM").first { !it.isNullOrBlank() }.uppercase()
        }

    /** Null si ce n'est pas un numéro de téléphone (expéditeur en lettres, numéro court). */
    fun international(numero: String): String? {
        val propre = numero.filter { it.isDigit() || it == '+' }
        if (propre.count { it.isDigit() } < 6) return null
        PhoneNumberUtils.formatNumberToE164(numero, pays)?.let { return it }
        // Un Android ancien ne connaît pas les préfixes récents : on complète alors le numéro nous-mêmes.
        return when {
            propre.startsWith("+") -> propre.takeIf { it.length in 9..16 }
            pays == "CM" && propre.length == 9 && propre[0] in "26" -> "+237$propre"
            propre.length in 10..15 && propre[0] != '0' -> "+$propre"
            else -> null
        }
    }

    /** La clé d'une conversation : le numéro international, ou l'expéditeur tel quel (« MTN », « 8787 »). */
    fun adresse(expediteur: String): String = international(expediteur) ?: expediteur.trim()

    fun nomOuNumero(numero: String): String = nom(numero) ?: afficher(numero)

    fun nom(numero: String): String? {
        if (!autorise || numero.any { it.isLetter() }) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(numero))
        return contexte.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun tous(): List<Fiche> {
        if (!autorise) return emptyList()
        val p = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val colonnes = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        val r = LinkedHashMap<String, Fiche>()
        contexte.contentResolver.query(p, colonnes, null, null, "${colonnes[0]} COLLATE LOCALIZED")?.use { c ->
            while (c.moveToNext()) {
                val n = international(c.getString(1) ?: continue) ?: continue
                r.getOrPut(n) { Fiche(n, c.getString(0) ?: afficher(n)) }
            }
        }
        return r.values.toList()
    }

    companion object {
        /** +237699000001 devient +237 6 99 00 00 01. */
        fun afficher(numero: String): String =
            if (!numero.startsWith("+")) numero
            else if (numero.startsWith("+237") && numero.length == 13) "+237 ${numero[4]} " + numero.drop(5).chunked(2).joinToString(" ")
            else PhoneNumberUtils.formatNumber(numero, Locale.getDefault().country) ?: numero
    }
}
