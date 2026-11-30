package au.screentime.kid.messages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import au.screentime.core.ui.AvatarColors
import au.screentime.core.ui.ScreenTimeTheme
import au.screentime.kid.R
import au.screentime.kid.ask.ErrorLine
import au.screentime.kid.ask.Look
import au.screentime.kid.ask.MAX_TEXT
import au.screentime.kid.ask.SendResult
import au.screentime.kid.ask.sendErrorText
import au.screentime.kid.status.KidStatus
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.launch

/** A parent's circle: their colour and initial. */
@Composable
private fun ParentCircle(name: String?, parents: List<String>, size: Int, ring: Color? = null) {
    val color = AvatarColors[parentColorIndex(name, parents)]
    Box(
        modifier = Modifier
            .size(size.dp)
            .then(if (ring != null) Modifier.border(2.dp, ring, CircleShape) else Modifier)
            .background(color, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = (name ?: "?").take(1).uppercase(),
            fontSize = (size * 0.42f).sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}

/**
 * The newest message from Mum or Dad as a card (docs/SPEC.md §12.13): white above the ring on the main screen (K1),
 * see-through on the night background of the block screen (K3). **OK, thanks** sends those words at once; **Reply**
 * (by day) or **Write back…** (at night) opens Messages; a question has **Yes** and **No** instead. Being on the
 * card counts as read.
 */
@Composable
fun ReplyCard(status: KidStatus, look: Look, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by KidMessages.source.messages.collectAsState()
    val closed by ClosedCards.ids.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val m = cardMessage(all, closed) ?: return
    // Read only while the kid can see it (docs/SPEC.md §12.13). Compose keeps composing a screen that is stopped,
    // so a message that arrives while the app is in the background, or the screen is off, must wait until the
    // screen is in front again; otherwise the parent sees "Seen" and the heads-up is taken down unread.
    LaunchedEffect(m.id, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { KidMessages.source.read(context, listOf(m.id)) }
    }
    var error by remember(m.id) { mutableStateOf<String?>(null) }
    var busy by remember(m.id) { mutableStateOf(false) }
    val colors = ScreenTimeTheme.colors
    val day = look == Look.DAY
    val text = if (day) MaterialTheme.colorScheme.onSurface else Color.White
    val muted = if (day) MaterialTheme.colorScheme.onSurfaceVariant else colors.onNight.copy(alpha = 0.8f)
    val zone = ZoneId.systemDefault()

    fun send(block: suspend () -> SendResult) {
        busy = true
        error = null
        scope.launch {
            val result = block()
            busy = false
            error = sendErrorText(result, status.parentsAnd)
            if (error == null) ClosedCards.close(m.id)
        }
    }

    Surface(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = if (day) MaterialTheme.colorScheme.surface else Color.White.copy(alpha = 0.12f),
        border = if (day) null else BorderStroke(1.dp, colors.onNight.copy(alpha = 0.25f)),
        shadowElevation = if (day) 3.dp else 0.dp,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                ParentCircle(m.byName, status.parentNames, 40)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (m.question && m.answer == null) askingLabel(m.byName) else cardWhen(m, Instant.now(), zone),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (m.question) FontWeight.Bold else FontWeight.Normal,
                        color = if (m.question && !day) Color(0xFF5EEAD4) else muted,
                    )
                    Text(m.body, style = MaterialTheme.typography.titleMedium, color = text)
                }
                IconButton(onClick = { ClosedCards.close(m.id) }, modifier = Modifier.size(32.dp).offset(x = 6.dp, y = (-6).dp)) {
                    Text("×", fontSize = 20.sp, color = muted)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pill = Modifier
                    .weight(1f)
                    .height(48.dp)
                if (m.question && m.answer == null) {
                    CardButton("Yes", primary = true, look = look, enabled = !busy, modifier = pill) {
                        send { KidMessages.source.answer(context, m.id, UUID.randomUUID().toString(), yes = true) }
                    }
                    CardButton("No", primary = false, look = look, enabled = !busy, modifier = pill) {
                        send { KidMessages.source.answer(context, m.id, UUID.randomUUID().toString(), yes = false) }
                    }
                } else {
                    CardButton(OK_THANKS, primary = false, look = look, enabled = !busy, modifier = pill) {
                        send { KidMessages.source.send(context, UUID.randomUUID().toString(), OK_THANKS, null) }
                    }
                    CardButton(if (day) "Reply" else "Write back…", primary = true, look = look, enabled = !busy, modifier = pill, onClick = onOpen)
                }
            }
            error?.let { ErrorLine(it) }
        }
    }
}

@Composable
private fun CardButton(text: String, primary: Boolean, look: Look, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = ScreenTimeTheme.colors
    val label: @Composable () -> Unit = { Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
    when {
        primary && look == Look.DAY -> Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            colors = ButtonDefaults.buttonColors(containerColor = colors.primarySoft, contentColor = colors.onPrimarySoft),
        ) { label() }
        primary -> Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            colors = ButtonDefaults.buttonColors(containerColor = colors.onNight, contentColor = colors.nightTop),
        ) { label() }
        look == Look.DAY -> OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) { label() }
        else -> OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            border = BorderStroke(1.dp, colors.onNight.copy(alpha = 0.45f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onNight),
        ) { label() }
    }
}

/**
 * Messages (docs/SPEC.md §12.13): the whole conversation with Mum and Dad, then the family's presets, the kid's own
 * words and **Send**. By day it covers the main screen (K2); on the block screen it is a sheet in the night colours
 * (K4) and the device stays locked. Everything on it counts as read.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesSheet(status: KidStatus, look: Look, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by KidMessages.source.messages.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // As for the card: everything on the sheet counts as read only while the sheet is on screen.
    LaunchedEffect(all.size, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val unread = all.filter { it.fromParent && it.readAt == null }.map { it.id }
            if (unread.isNotEmpty()) KidMessages.source.read(context, unread)
            ClosedCards.close(*all.filter { it.fromParent }.map { it.id }.toTypedArray())
        }
    }
    val colors = ScreenTimeTheme.colors
    val night = look == Look.NIGHT
    val sheetColor = if (night) colors.nightTop else MaterialTheme.colorScheme.background
    val text = if (night) Color.White else MaterialTheme.colorScheme.onSurface
    val muted = if (night) colors.onNight.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
    var own by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // A new id when the words change; the same one for a retry.
    val ownId = remember(own) { UUID.randomUUID().toString() }
    val zone = ZoneId.systemDefault()
    val list = rememberLazyListState()
    LaunchedEffect(all.size) { if (all.isNotEmpty()) list.scrollToItem(all.size - 1) }

    fun send(id: String, body: String, presetId: String?, after: () -> Unit = {}) {
        sending = true
        error = null
        scope.launch {
            val result = KidMessages.source.send(context, id, body, presetId)
            sending = false
            error = sendErrorText(result, status.parentsAnd)
            if (error == null) after()
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDone,
        sheetState = sheetState,
        containerColor = sheetColor,
        contentColor = text,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .imePadding(),
        ) {
            Row(
                modifier = Modifier.padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row {
                    status.parentNames.take(2).forEachIndexed { i, name ->
                        Box(Modifier.offset(x = (-10 * i).dp)) { ParentCircle(name, status.parentNames, 34, ring = sheetColor) }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(status.parentsAnd, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = text)
                    Text("They both see what you send", style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                IconButton(onClick = onDone) { Text("×", fontSize = 26.sp, color = muted) }
            }
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
            ) {
                if (all.isEmpty()) {
                    item {
                        Text(
                            text = "No messages yet. Write to ${status.parentsAnd} below.",
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = muted,
                        )
                    }
                }
                items(all, key = { it.id }) { m ->
                    Bubble(m, status, look, zone, enabled = !sending) { yes ->
                        sending = true
                        error = null
                        scope.launch {
                            val result = KidMessages.source.answer(context, m.id, UUID.randomUUID().toString(), yes)
                            sending = false
                            error = sendErrorText(result, status.parentsAnd)
                        }
                    }
                }
            }
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 16.dp)) {
                if (status.presets.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        status.presets.forEach { p ->
                            OutlinedButton(
                                onClick = { send(UUID.randomUUID().toString(), p.text, p.id) },
                                enabled = !sending,
                                modifier = Modifier.heightIn(min = 48.dp),
                                border = BorderStroke(1.dp, if (night) colors.onNight.copy(alpha = 0.45f) else colors.primary),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = if (night) colors.onNight else colors.primary),
                            ) {
                                Text(p.text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = own,
                        onValueChange = { own = it.take(MAX_TEXT) },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(if (night) "Write to ${status.parentsAnd}" else "Or write your own") },
                        suffix = { Text("${own.length}/$MAX_TEXT", style = MaterialTheme.typography.labelSmall, color = muted) },
                        shape = RoundedCornerShape(26.dp),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        colors = if (night) {
                            OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedContainerColor = Color.White.copy(alpha = 0.08f),
                                unfocusedContainerColor = Color.White.copy(alpha = 0.08f),
                                focusedBorderColor = colors.onNight,
                                unfocusedBorderColor = Color.Transparent,
                                cursorColor = colors.onNight,
                                focusedPlaceholderColor = muted,
                                unfocusedPlaceholderColor = muted,
                            )
                        } else {
                            OutlinedTextFieldDefaults.colors()
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledIconButton(
                        onClick = { send(ownId, own, null) { own = "" } },
                        enabled = own.isNotBlank() && !sending,
                        modifier = Modifier.size(52.dp),
                        colors = if (night) {
                            IconButtonDefaults.filledIconButtonColors(containerColor = colors.onNight, contentColor = colors.nightTop)
                        } else {
                            IconButtonDefaults.filledIconButtonColors()
                        },
                    ) {
                        Icon(painterResource(R.drawable.ic_send), contentDescription = "Send")
                    }
                }
                error?.let { ErrorLine(it) }
            }
        }
    }
}

/** A bubble: the kid's own on the right, a parent's on the left with their circle; a question has Yes and No. */
@Composable
private fun Bubble(m: KidChatMessage, status: KidStatus, look: Look, zone: ZoneId, enabled: Boolean, onAnswer: (Boolean) -> Unit) {
    val colors = ScreenTimeTheme.colors
    val night = look == Look.NIGHT
    val muted = if (night) colors.onNight.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
    if (!m.fromParent) {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Text(
                text = m.body,
                modifier = Modifier
                    .widthIn(max = 290.dp)
                    .background(if (night) colors.onNight else colors.primary, RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                fontSize = 17.sp,
                color = if (night) colors.nightTop else colors.onPrimary,
            )
            Text(kidMetaLine(m, zone), modifier = Modifier.padding(top = 2.dp, end = 4.dp), style = MaterialTheme.typography.bodySmall, color = muted)
        }
        return
    }
    val open = m.question && m.answer == null
    Row(verticalAlignment = Alignment.Bottom) {
        ParentCircle(m.byName, status.parentNames, 32)
        Spacer(Modifier.width(8.dp))
        Column {
            Column(
                modifier = Modifier
                    .widthIn(max = 290.dp)
                    .then(
                        if (night) {
                            Modifier.background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp))
                        } else {
                            Modifier
                                .border(1.dp, colors.outline, RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp))
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp))
                        },
                    )
                    .then(if (open) Modifier.border(1.dp, colors.primary, RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (m.question) {
                    Text(
                        text = askingLabel(m.byName),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (night) Color(0xFF5EEAD4) else colors.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                Text(m.body, fontSize = 17.sp, color = if (night) Color.White else MaterialTheme.colorScheme.onSurface)
                if (open) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CardButton("Yes", primary = true, look = look, enabled = enabled, modifier = Modifier.weight(1f).height(52.dp)) { onAnswer(true) }
                        CardButton("No", primary = false, look = look, enabled = enabled, modifier = Modifier.weight(1f).height(52.dp)) { onAnswer(false) }
                    }
                }
                answeredLine(m)?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = muted)
                }
            }
            Text(kidMetaLine(m, zone), modifier = Modifier.padding(top = 2.dp, start = 4.dp), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}
