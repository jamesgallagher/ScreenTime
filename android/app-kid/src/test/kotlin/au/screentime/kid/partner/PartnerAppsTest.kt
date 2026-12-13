package au.screentime.kid.partner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which updates the kid app installs for another app (docs/SPEC.md §12.1). */
class PartnerAppsTest {
    private val partners = mapOf("com.example.words" to "aa", "com.example.other" to "bb")
    private val installed = SignedApp("com.example.words", 4, setOf("aa"))
    private val newer = installed.copy(versionCode = 5)

    @Test
    fun aNewerVersionWithTheSameKeyIsInstalled() = assertNull(refusal(installed, newer, partners))

    @Test
    fun anUnknownAppIsRefused() {
        val game = SignedApp("com.example.game", 1, setOf("aa"))
        assertEquals("not a known app", refusal(game, game.copy(versionCode = 2), partners))
        assertEquals("not a known app", refusal(null, newer, partners))
    }

    @Test
    fun anAppPretendingToBeAKnownOneIsRefused() =
        assertEquals("the app has another signature", refusal(installed.copy(signers = setOf("cc")), newer, partners))

    @Test
    fun aKnownAppCannotInstallAnotherApp() {
        assertEquals("the file is another app", refusal(installed, newer.copy(packageName = "com.example.game"), partners))
        assertEquals("the file is another app", refusal(installed, SignedApp("com.example.other", 9, setOf("bb")), partners))
    }

    @Test
    fun aFileWithAnotherOrAnExtraOrNoSignatureIsRefused() {
        for (signers in listOf(setOf("cc"), setOf("aa", "cc"), emptySet())) {
            assertEquals("the file has another signature", refusal(installed, newer.copy(signers = signers), partners))
        }
    }

    @Test
    fun theSameOrAnOlderVersionIsRefused() {
        assertEquals("the file is not newer", refusal(installed, newer.copy(versionCode = 4), partners))
        assertEquals("the file is not newer", refusal(installed, newer.copy(versionCode = 3), partners))
    }

    @Test
    fun aFileThatIsNotAnApkIsRefused() = assertEquals("not a readable APK", refusal(installed, null, partners))

    @Test
    fun theAppReopensOnlyWhenNothingElseHasTheScreen() {
        assertTrue(mayReopen(screenOn = true, locked = false, sos = false))
        assertFalse(mayReopen(screenOn = false, locked = false, sos = false))
        assertFalse(mayReopen(screenOn = true, locked = true, sos = false))
        assertFalse(mayReopen(screenOn = true, locked = false, sos = true))
    }
}
