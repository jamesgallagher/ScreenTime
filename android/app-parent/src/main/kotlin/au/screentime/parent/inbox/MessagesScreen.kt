package au.screentime.parent.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import au.screentime.core.model.api.DeviceForm
import au.screentime.core.model.api.Kid
import au.screentime.core.model.api.KidKind
import au.screentime.core.ui.AvatarColors
import au.screentime.core.ui.ScreenTimeTheme
import au.screentime.parent.R
import au.screentime.parent.kids.formBadge
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

/** A kid's avatar: a circle in their colour with the initial; a shared device's is slate with a tablet. */
@Composable
fun KidCircle(name: String, kid: Kid?, size: Int = 44) {
    val shared = kid?.kind == KidKind.SHARED
    val color = kid?.let { AvatarColors.getOrElse(it.avatarColor.ordinal) { AvatarColors[0] } } ?: AvatarColors[7]
    Box(
        modifier = Modifier
            .size(size.dp)
            .background(color, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (shared) formBadge(DeviceForm.TABLET) else name.trim().take(1).uppercase(),
            style = if (size >= 40) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}

/**
 * Inbox › Messages (docs/SPEC.md §12.13, P2): one row per kid or shared device with any message, newest first, in
 * bold with a dot while a kid's messages are unseen; New message picks a kid.
 */
@Composable
fun MessagesList(vm: MessagesViewModel, kids: List<Kid>, zone: ZoneId) {
    val state = vm.state
    var picking by rememberSaveable { mutableStateOf(false) }
    val now = Instant.now()
    Box(modifier = Modifier.fillMaxSize()) {
        when {
            state.conversations == null && state.error == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            state.conversations == null -> Text(
                text = state.error.orEmpty(),
                modifier = Modifier.padding(16.dp),
                color = ScreenTimeTheme.colors.critical,
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.conversations.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("No messages yet", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "When a kid writes to you, or you write to them, it shows here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ScreenTimeTheme.colors.muted,
                            )
                        }
                    }
                } else {
                    item {
                        Card(
                            shape = MaterialTheme.shapes.medium,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, ScreenTimeTheme.colors.outline),
                        ) {
                            state.conversations.forEachIndexed { index, c ->
                                if (index > 0) HorizontalDivider(color = ScreenTimeTheme.colors.outline)
                                ConversationRow(c, kids.find { it.id == c.kidId }, now, zone) { vm.open(c.kidId) }
                            }
                        }
                    }
                    item {
                        Text(
                            text = "One conversation per kid. Both parents see it, and each reply shows who sent it.",
                            modifier = Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = ScreenTimeTheme.colors.muted,
                        )
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { picking = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
            text = { Text("New message") },
        )
    }
    if (picking) {
        KidPicker(kids, onDismiss = { picking = false }) {
            picking = false
            vm.open(it)
        }
    }
}

@Composable
private fun ConversationRow(c: Conversation, kid: Kid?, now: Instant, zone: ZoneId, onOpen: () -> Unit) {
    val unseen = c.unseen > 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "Open the conversation with ${c.kidName}", onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KidCircle(c.kidName, kid)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = c.kidName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (unseen) FontWeight.Bold else FontWeight.Medium,
                )
                Text(
                    text = whenText(c.last.createdAt, now, zone),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (unseen) FontWeight.Bold else FontWeight.Normal,
                    color = if (unseen) MaterialTheme.colorScheme.primary else ScreenTimeTheme.colors.muted,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = lastLine(c.last),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (unseen) FontWeight.Medium else FontWeight.Normal,
                    color = if (unseen) MaterialTheme.colorScheme.onSurface else ScreenTimeTheme.colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (unseen) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                }
            }
        }
    }
}

/** New message: every kid and shared device that is not archived. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KidPicker(kids: List<Kid>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = ScreenTimeTheme.colors.raised) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            Text("New message", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                text = "Who is it for? Both parents see the conversation.",
                style = MaterialTheme.typography.bodyMedium,
                color = ScreenTimeTheme.colors.muted,
            )
            Spacer(Modifier.height(12.dp))
            kids.forEach { kid ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onPick(kid.id) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KidCircle(kid.name, kid, size = 40)
                    Spacer(Modifier.width(12.dp))
                    Text(kid.name, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/**
 * One kid's conversation (docs/SPEC.md §12.13, P3): the messages oldest first with day headings and grants between
 * them, then the quick replies, the field and the Yes / No tick box. While it is on screen and the app is resumed, the
 * kid's messages are seen; behind another tab or with the app in the background they are not.
 */
@Composable
fun ConversationScreen(vm: MessagesViewModel, kid: Kid?, kidName: String, status: String?, zone: ZoneId) {
    val state = vm.state
    val scope = rememberCoroutineScope()
    BackHandler { vm.close() }
    var body by rememberSaveable(kidName) { mutableStateOf("") }
    var question by rememberSaveable(kidName) { mutableStateOf(false) }
    val now = Instant.now()
    val items = state.view?.let { conversationItems(it, now, zone) }.orEmpty()
    val list = rememberLazyListState()
    // To the newest message when one arrives; Show older adds above it, so it does not jump. The Show older row is
    // the list's first item when it is there.
    val rows = items.size + if (state.view?.olderBefore != null) 1 else 0
    LaunchedEffect(items.lastOrNull()?.key) { if (items.isNotEmpty()) list.scrollToItem(rows - 1) }
    val kidId = state.open ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(kidId, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.shown(kidId)
            try {
                awaitCancellation()
            } finally {
                vm.hidden(kidId)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.close() }) {
                    Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back to Messages")
                }
                KidCircle(kidName, kid, size = 36)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(kidName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    status?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = ScreenTimeTheme.colors.muted, maxLines = 1)
                    }
                }
            }
        }
        HorizontalDivider(color = ScreenTimeTheme.colors.outline)
        Box(modifier = Modifier.weight(1f)) {
            when {
                state.view == null && state.error != null -> Text(
                    text = state.error,
                    modifier = Modifier.padding(16.dp),
                    color = ScreenTimeTheme.colors.critical,
                )
                state.view == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                items.isEmpty() -> Text(
                    text = "No messages with $kidName yet. What you send shows on $kidName's devices, even when they are locked.",
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ScreenTimeTheme.colors.muted,
                )
                else -> LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                ) {
                    if (state.view.olderBefore != null) {
                        item(key = "older") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = { vm.loadOlder() }, enabled = !state.loadingOlder) {
                                    Text(if (state.loadingOlder) "Loading…" else "Show older messages")
                                }
                            }
                        }
                    }
                    items(items, key = { it.key }) { item ->
                        when (item) {
                            is ConversationItem.Day -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(item.text, style = MaterialTheme.typography.labelMedium, color = ScreenTimeTheme.colors.muted)
                            }
                            is ConversationItem.Note -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = "${item.note.text} · ${timeOfDay(Instant.parse(item.note.at), zone)}",
                                    modifier = Modifier
                                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ScreenTimeTheme.colors.muted,
                                )
                            }
                            is ConversationItem.Item -> Bubble(item.message, vm.me, kidName, zone)
                        }
                    }
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)) {
                QuickReplies(state.presets, enabled = !state.sending) { text ->
                    scope.launch { vm.send(kidId, text) }
                }
                Spacer(Modifier.height(8.dp))
                MessageField(
                    value = body,
                    onValueChange = { body = it.take(MESSAGE_MAX_LENGTH) },
                    placeholder = "Message $kidName",
                    sending = state.sending,
                ) {
                    val text = body
                    val ask = question
                    scope.launch {
                        if (vm.send(kidId, text, ask)) {
                            body = ""
                            question = false
                        }
                    }
                }
                state.sendError?.let {
                    Text(it, modifier = Modifier.padding(top = 4.dp), color = ScreenTimeTheme.colors.critical, style = MaterialTheme.typography.bodySmall)
                }
                Row(
                    modifier = Modifier.clickable(role = Role.Checkbox) { question = !question },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = question, onCheckedChange = { question = it })
                    Text("Ask with Yes / No buttons", style = MaterialTheme.typography.bodyMedium, color = ScreenTimeTheme.colors.muted)
                }
            }
        }
    }
}

/** A message bubble: the kid's on the left in white, yours filled teal on the right, the other parent's light teal. */
@Composable
private fun Bubble(m: ChatMessage, me: String, kidName: String, zone: ZoneId) {
    val colors = ScreenTimeTheme.colors
    val mine = !m.fromKid && m.byName == me
    val shape = if (m.fromKid) RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp) else RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)
    val background = when {
        m.fromKid -> MaterialTheme.colorScheme.surface
        mine -> MaterialTheme.colorScheme.primary
        else -> colors.primarySoft
    }
    val text = when {
        m.fromKid -> MaterialTheme.colorScheme.onSurface
        mine -> MaterialTheme.colorScheme.onPrimary
        else -> colors.onPrimarySoft
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (m.fromKid) Alignment.Start else Alignment.End,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 290.dp)
                .then(if (m.fromKid) Modifier.border(1.dp, colors.outline, shape) else Modifier)
                .background(background, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (m.question) {
                Text("YES / NO QUESTION", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = text.copy(alpha = 0.8f))
            }
            Text(m.body, style = MaterialTheme.typography.bodyLarge, color = text)
        }
        val answer = answerLine(m, kidName)
        Text(
            text = listOfNotNull(metaLine(m, me, zone), answer).joinToString(" · "),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = ScreenTimeTheme.colors.muted,
        )
    }
}

/** The parents' quick replies as a row that scrolls sideways; a tap sends at once. */
@Composable
fun QuickReplies(presets: List<String>, enabled: Boolean, max: Int = Int.MAX_VALUE, onPick: (String) -> Unit) {
    if (presets.isEmpty()) return
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        presets.take(max).forEach { text ->
            OutlinedButton(
                onClick = { onPick(text) },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 14.dp),
                modifier = Modifier.height(36.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            ) {
                Text(text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** The message field: rounded, with the 0/160 count and a round Send button. */
@Composable
fun MessageField(value: String, onValueChange: (String) -> Unit, placeholder: String, sending: Boolean, onSend: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text(placeholder) },
            suffix = { Text("${value.trim().length}/$MESSAGE_MAX_LENGTH", style = MaterialTheme.typography.labelSmall, color = ScreenTimeTheme.colors.muted) },
            shape = RoundedCornerShape(24.dp),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = ScreenTimeTheme.colors.outline),
        )
        Spacer(Modifier.width(8.dp))
        FilledIconButton(
            onClick = onSend,
            enabled = canSend(value) && !sending,
            modifier = Modifier.size(48.dp),
        ) {
            if (sending) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            } else {
                Icon(painterResource(R.drawable.ic_send), contentDescription = "Send")
            }
        }
    }
}
