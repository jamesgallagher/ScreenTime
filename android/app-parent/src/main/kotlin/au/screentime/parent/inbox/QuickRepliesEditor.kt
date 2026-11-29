package au.screentime.parent.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import au.screentime.core.ui.ScreenTimeTheme
import au.screentime.parent.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** At most this many quick replies, as for the kids' presets. */
const val MAX_REPLY_PRESETS = 10

/**
 * Settings › Quick replies (docs/SPEC.md §12.13): the parents' replies to a kid with one tap, shared by every parent.
 * The first three show in Waiting for you and the notification. The whole list is saved at once, in this order.
 */
@Composable
fun QuickRepliesEditor(vm: MessagesViewModel) {
    val saved = vm.state.presets
    var draft by remember(saved) { mutableStateOf(saved) }
    var status by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val invalid = draft.any { it.trim().isEmpty() || it.trim().length > MESSAGE_MAX_LENGTH }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Your replies to a kid with one tap. The first three show in Waiting for you and in the notification.",
            style = MaterialTheme.typography.bodyMedium,
            color = ScreenTimeTheme.colors.muted,
        )
        draft.forEachIndexed { index, text ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { v ->
                        draft = draft.toMutableList().also { it[index] = v.take(MESSAGE_MAX_LENGTH) }
                        status = null
                    },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    isError = text.trim().isEmpty(),
                    label = { Text("Reply ${index + 1}") },
                )
                IconButton(onClick = {
                    draft = draft.filterIndexed { i, _ -> i != index }
                    status = null
                }) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = "Remove reply ${index + 1}")
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = { draft = draft + "" },
                enabled = draft.size < MAX_REPLY_PRESETS,
            ) {
                Text(if (draft.size < MAX_REPLY_PRESETS) "Add a reply" else "$MAX_REPLY_PRESETS replies at most")
            }
            status?.let {
                Text(it, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = ScreenTimeTheme.colors.muted)
            } ?: androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    saving = true
                    scope.launch {
                        status = try {
                            vm.savePresets(draft.map { it.trim() })
                            "Saved."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "That didn't save. Try again."
                        }
                        saving = false
                    }
                },
                enabled = draft != saved && !invalid && !saving,
            ) {
                Text("Save")
            }
        }
    }
}
