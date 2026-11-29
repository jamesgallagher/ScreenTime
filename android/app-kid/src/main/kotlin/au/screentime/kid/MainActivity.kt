package au.screentime.kid

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import au.screentime.core.ui.ScreenTimeTheme
import au.screentime.kid.messages.OpenMessages
import au.screentime.kid.service.KidService
import au.screentime.kid.setup.SetupScreen
import au.screentime.kid.setup.SetupViewModel

/** The extra a tapped message notification carries, so the main screen opens Messages (docs/SPEC.md §12.13). */
const val OPEN_MESSAGES = "au.screentime.kid.OPEN_MESSAGES"

class MainActivity : ComponentActivity() {
    private val setup: SetupViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ScreenTimeTheme {
                SetupScreen(setup)
            }
        }
        // A tapped message notification opens Messages once the main screen is up. Taken off the intent, so a rotation
        // does not open it again.
        if (intent?.getBooleanExtra(OPEN_MESSAGES, false) == true) {
            OpenMessages.open()
            intent.removeExtra(OPEN_MESSAGES)
        }
        // Opened from an enrolment link. Not again after a rotation, which would send the same code twice.
        if (savedInstanceState == null) intent?.dataString?.let(setup::onLink)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(OPEN_MESSAGES, false)) {
            OpenMessages.open()
            intent.removeExtra(OPEN_MESSAGES)
        }
        intent.dataString?.let(setup::onLink)
    }

    override fun onResume() {
        super.onResume()
        // Picks up a Device Owner set while the app was open, and applies the policies again once enrolled.
        setup.refresh()
        // The kid opened the app: sync now, so the new unreadMessages is seen and a message read here has its
        // notification taken down without waiting for the next five-minute sync (docs/SPEC.md §12.13).
        KidService.syncSoon(this)
    }
}
