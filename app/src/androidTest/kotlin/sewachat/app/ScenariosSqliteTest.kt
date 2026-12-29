package sewachat.app

import androidx.test.platform.app.InstrumentationRegistry
import sewachat.protocole.Stockage
import sewachat.scenarios.Scenarios

/** Les scénarios du protocole, cette fois avec la vraie base du téléphone. */
class ScenariosSqliteTest : Scenarios() {
    override fun stockage(nom: String): Stockage = BaseSqlite(InstrumentationRegistry.getInstrumentation().targetContext, null)
}
