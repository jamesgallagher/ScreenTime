package au.screentime.parent.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import au.screentime.core.model.api.NotificationKind
import au.screentime.core.model.api.NotificationPref
import au.screentime.core.model.api.NotificationPrefsPutItem
import au.screentime.core.ui.ScreenTimeTheme
import au.screentime.parent.ParentApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings › Notifications (docs/SPEC.md §13): which alerts this parent's phone gets, from
 * `GET /v1/me/notification-prefs`. Each switch saves at once with `PUT`; SOS and the requests that wait for an answer
 * are always on. The web's Notifications card, for parity.
 */
@Composable
fun NotificationsCard() {
    val session = (LocalContext.current.applicationContext as ParentApp).session
    val scope = rememberCoroutineScope()
    var prefs by remember { mutableStateOf<List<NotificationPref>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<NotificationKind?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        try {
            prefs = session.call { getMeNotificationPrefs() }
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Can't load your notifications. Check the internet connection."
        }
    }
    Text(
        text = "Alerts on this phone. These are yours only. The Inbox always shows everything.",
        style = MaterialTheme.typography.bodyMedium,
        color = ScreenTimeTheme.colors.muted,
    )
    val list = prefs
    when {
        list == null && error != null -> {
            Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = ScreenTimeTheme.colors.critical)
            TextButton(onClick = { attempt++ }) { Text("Try again") }
        }
        list == null -> CircularProgressIndicator(Modifier.padding(8.dp))
        else -> Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            sortedPrefs(list).forEachIndexed { index, pref ->
                if (index > 0) HorizontalDivider(color = ScreenTimeTheme.colors.outline)
                val text = notificationText(pref.kind)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text.title, style = MaterialTheme.typography.bodyLarge)
                        Text(text.detail, style = MaterialTheme.typography.bodySmall, color = ScreenTimeTheme.colors.muted)
                    }
                    Spacer(Modifier.width(12.dp))
                    if (pref.essential) {
                        Text("Always on", style = MaterialTheme.typography.labelMedium, color = ScreenTimeTheme.colors.muted)
                    } else {
                        Switch(
                            checked = pref.enabled,
                            enabled = saving == null,
                            modifier = Modifier.semantics { contentDescription = text.title },
                            onCheckedChange = { on ->
                                saving = pref.kind
                                scope.launch {
                                    try {
                                        prefs = session.call { putMeNotificationPrefs(listOf(NotificationPrefsPutItem(pref.kind, on))) }
                                        error = null
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        error = "That didn't save. Try again."
                                    }
                                    saving = null
                                }
                            },
                        )
                    }
                }
            }
            if (error != null) {
                Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = ScreenTimeTheme.colors.critical)
            }
        }
    }
}
