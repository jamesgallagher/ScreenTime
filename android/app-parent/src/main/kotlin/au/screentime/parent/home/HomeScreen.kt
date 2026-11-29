package au.screentime.parent.home

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.repeatOnLifecycle
import au.screentime.core.model.api.Me
import au.screentime.core.model.api.Sos
import au.screentime.core.ui.ScreenTimeTheme
import au.screentime.parent.R
import au.screentime.parent.auth.Session
import au.screentime.parent.inbox.InboxNews
import au.screentime.parent.inbox.InboxScreen
import au.screentime.parent.inbox.InboxViewModel
import au.screentime.parent.inbox.MessagesNews
import au.screentime.parent.inbox.MessagesViewModel
import au.screentime.parent.inbox.kidStatusLine
import au.screentime.parent.inbox.unseenKids
import au.screentime.parent.inbox.Waiting
import au.screentime.parent.inbox.WaitingStrip
import au.screentime.parent.kids.KidsScreen
import au.screentime.parent.kids.KidsViewModel
import au.screentime.parent.reports.ReportsScreen
import au.screentime.parent.reports.ReportsViewModel
import au.screentime.parent.sos.SosActivity
import au.screentime.parent.sos.SosAlarm
import au.screentime.parent.sos.SosNews
import au.screentime.parent.today.REFRESH_MS
import au.screentime.parent.today.TodayScreen
import au.screentime.parent.today.TodayViewModel
import au.screentime.parent.update.ParentUpdates
import au.screentime.parent.update.UpdateRow
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The five tabs of the parent app (docs/SPEC.md §16.4). */
enum class Tab(val label: String, val icon: Int) {
    TODAY("Today", R.drawable.ic_today),
    INBOX("Inbox", R.drawable.ic_inbox),
    KIDS("Kids", R.drawable.ic_kids),
    REPORTS("Reports", R.drawable.ic_reports),
    SETTINGS("Settings", R.drawable.ic_settings),
}

/** The home screen: the five tabs and the bottom navigation (docs/SPEC.md §16.4). */
@Composable
fun HomeScreen(
    me: Me,
    today: TodayViewModel,
    inbox: InboxViewModel,
    messages: MessagesViewModel,
    kids: KidsViewModel,
    reports: ReportsViewModel,
    session: Session,
    secure: Boolean,
    onSignOut: () -> Unit,
    onParentMode: (Waiting.ParentMode) -> Unit,
) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val context = androidx.compose.ui.platform.LocalContext.current
    var sosList by remember { mutableStateOf<List<Sos>?>(null) }
    messages.me = me.parent?.displayName ?: "You"
    // Poll the Inbox and the active SOSes on every tab, so the waiting strip and the SOS banner are right.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            suspend fun loadSos() {
                try {
                    sosList = session.call { getSos(active = true) }
                } catch (e: Exception) {
                    // Ignore failures and keep the last list.
                }
            }
            loadSos()
            // The app's own update: checks when one is due (docs/SPEC.md §12.7).
            ParentUpdates.source.onForeground()
            launch {
                while (true) {
                    inbox.load()
                    messages.load()
                    delay(REFRESH_MS)
                    loadSos()
                }
            }
            launch {
                // A push arrived: the Inbox and the waiting strip update now, not at the next 30 s poll.
                InboxNews.changed.collect {
                    if (it > 0) {
                        inbox.load()
                        messages.load()
                    }
                }
            }
            SosNews.changed.collect {
                loadSos()
            }
        }
    }
    var tab by rememberSaveable { mutableStateOf(Tab.TODAY) }
    // Today's message button, Open conversation and a message notification open the kid's conversation.
    LaunchedEffect(Unit) {
        MessagesNews.open.collect { asked ->
            if (asked != null) {
                tab = Tab.INBOX
                messages.open(asked.second)
                MessagesNews.open.value = null
            }
        }
    }
    val unseen = unseenKids(messages.state.conversations.orEmpty())
    fun openSos(sos: Sos) {
        val intent = Intent(context, SosActivity::class.java)
            .putExtra(SosAlarm.EXTRA_SOS_ID, sos.id)
            .putExtra(SosAlarm.EXTRA_KID_NAME, sos.kidName)
            .putExtra(SosAlarm.EXTRA_DEVICE_NAME, sos.deviceName)
        context.startActivity(intent)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                for (t in Tab.values()) {
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = {
                            if (t == Tab.INBOX && tab == Tab.INBOX) messages.close()
                            tab = t
                        },
                        icon = {
                            if (t == Tab.INBOX && unseen > 0) {
                                BadgedBox(badge = { Badge { Text("$unseen") } }) {
                                    Icon(painterResource(t.icon), contentDescription = "Inbox, $unseen with new messages")
                                }
                            } else {
                                Icon(painterResource(t.icon), contentDescription = null)
                            }
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            // A red banner at the very top while any SOS is on, newest first.
            val activeSos = sosList
            if (activeSos != null && activeSos.isNotEmpty()) {
                for (sos in activeSos) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 16.dp),
                        color = ScreenTimeTheme.colors.danger,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "SOS from ${sos.kidName} is on",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { openSos(sos) }) {
                                Text("See it", color = Color.White)
                            }
                        }
                    }
                }
            }
            val familyZone = runCatching { ZoneId.of(me.family!!.timezone) }.getOrElse { ZoneId.systemDefault() }
            // A newer ST Parent, on every tab; nothing while an SOS is on or when there is nothing newer.
            UpdateRow(sosActive = !activeSos.isNullOrEmpty())
            // Everything a kid is waiting on, on every tab; nothing at all when nothing waits.
            // Hidden while a conversation is open: it has its own field, and the keyboard needs the room.
            if (!(tab == Tab.INBOX && messages.state.open != null)) WaitingStrip(inbox, messages, familyZone, onParentMode)
            Box(modifier = Modifier.weight(1f)) {
                when (tab) {
                    Tab.TODAY -> TodayScreen(today)
                    Tab.INBOX -> InboxScreen(inbox, messages, familyZone) { id ->
                        kidStatusLine(today.state.today?.kids?.find { it.id == id })
                    }
                    Tab.KIDS -> KidsScreen(kids, familyZone)
                    Tab.REPORTS -> ReportsScreen(reports, kids, familyZone)
                    Tab.SETTINGS -> SettingsScreen(me, secure, onSignOut, sosActive = !activeSos.isNullOrEmpty(), messages = messages)
                }
            }
        }
    }
}

/** The title of a tab. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyLarge,
                color = ScreenTimeTheme.colors.muted,
            )
        }
    }
}

/** For a sign-in that has no family (the super admin only, docs/SPEC.md §6.2). */
@Composable
fun NoFamilyScreen(me: Me, onSignOut: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "No family here",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "This sign-in is the super admin only. Set up families in the Screen Time web app.",
            style = MaterialTheme.typography.bodyLarge,
            color = ScreenTimeTheme.colors.muted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        OutlinedButton(
            onClick = onSignOut,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Sign out")
        }
    }
}
