package sewachat.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import sewachat.app.ui.PremiereOuverture
import sewachat.app.ui.ThemeSewaChat
import java.io.File

class PremiereOuvertureTest {
    @get:Rule val ecran = createAndroidComposeRule<ComponentActivity>()

    @Test fun demandeDAutorisation() {
        ecran.setContent { ThemeSewaChat(false) { PremiereOuverture {} } }
        ecran.onNodeWithText("Autoriser les SMS").assertIsDisplayed()
        val i = InstrumentationRegistry.getInstrumentation()
        Thread.sleep(700)
        val d = File(i.targetContext.getExternalFilesDir(null), "ecrans").apply { mkdirs() }
        File(d, "clair-00-premiere-ouverture.png").outputStream().use { i.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
