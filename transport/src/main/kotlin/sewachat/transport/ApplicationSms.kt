package sewachat.transport

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony

/** Une seule application est l'application SMS du téléphone : elle reçoit tout, et tient le registre des SMS. */
object ApplicationSms {
    fun parDefaut(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 29) c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS)
        else Telephony.Sms.getDefaultSmsPackage(c) == c.packageName

    /** Le choix affiché par Android lui-même. */
    fun demande(c: Context): Intent =
        if (Build.VERSION.SDK_INT >= 29) c.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_SMS)
        else Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, c.packageName)
}
