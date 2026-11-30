package au.screentime.kid.service

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.Bundle
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import au.screentime.core.model.api.ApiClient
import au.screentime.core.model.api.DeviceEventKind
import au.screentime.core.model.api.KidKind
import au.screentime.core.model.api.PushTokenPut
import au.screentime.core.model.api.SearchEngine
import au.screentime.core.model.api.SearchIn
import au.screentime.core.model.api.SearchesUpload
import au.screentime.core.model.api.SearchesUploadCapture
import au.screentime.core.model.api.SiteLookupIn
import au.screentime.core.model.api.SiteLookupsUpload
import au.screentime.core.model.api.valueOrNull
import au.screentime.core.time.evaluate
import au.screentime.kid.admin.KidDeviceAdminReceiver
import au.screentime.kid.admin.Policies
import au.screentime.kid.BuildConfig
import au.screentime.kid.sites.uploadLookups
import au.screentime.kid.block.BlockActivity
import au.screentime.kid.data.FileStateStore
import au.screentime.kid.data.KidDatabase
import au.screentime.kid.data.PrefsClockStore
import au.screentime.kid.data.RoomSegmentStore
import au.screentime.kid.data.RoomSearchStore
import au.screentime.kid.enrol.EnrolmentStore
import au.screentime.kid.live.Answer
import au.screentime.kid.live.LiveChannel
import au.screentime.kid.live.answerOf
import au.screentime.kid.live.liveUrl
import au.screentime.kid.live.parentModeNewsOf
import au.screentime.kid.messages.KidChatMessage
import au.screentime.kid.messages.ServerKidMessages
import au.screentime.kid.live.messagesChangedOf
import au.screentime.kid.messages.missedParentMessages
import au.screentime.kid.messages.newParentMessages
import au.screentime.kid.messages.notificationsToCancel
import au.screentime.kid.messages.shouldBuzz
import au.screentime.kid.parentmode.CodeSession
import au.screentime.kid.parentmode.ParentModeApi
import au.screentime.kid.parentmode.ParentModeStore
import au.screentime.kid.parentmode.parentModeNow
import au.screentime.kid.push.KidFirebase
import au.screentime.kid.push.grantNewsOf
import au.screentime.kid.push.grantText
import au.screentime.kid.sos.SOS_TICK_MS
import au.screentime.kid.sos.SosApi
import au.screentime.kid.sos.SosController
import au.screentime.kid.sos.sosNewsOf
import au.screentime.core.time.LockReason
import au.screentime.kid.apps.cutAt
import au.screentime.kid.status.FreeApp
import au.screentime.kid.status.StatusHub
import au.screentime.kid.status.WarningTracker
import au.screentime.kid.status.kidStatus
import au.screentime.kid.status.nextCheckAtMs
import au.screentime.kid.sync.Syncer
import au.screentime.kid.update.AskedNote
import au.screentime.kid.update.AppUpdater
import au.screentime.kid.update.KidUpdateSource
import au.screentime.kid.update.KidUpdates
import au.screentime.kid.update.RemoteUpdateAction
import au.screentime.kid.update.RemoteUpdateNote
import au.screentime.kid.update.remoteUpdateAction
import au.screentime.kid.sync.TrustedClock
import au.screentime.kid.searches.SearchCapture
import au.screentime.kid.tamper.CaughtActivity
import au.screentime.kid.apps.AppWatcher
import au.screentime.kid.tamper.TamperApi
import au.screentime.kid.tamper.TamperStore
import au.screentime.kid.tamper.caughtLine
import au.screentime.kid.tamper.clockJumpMin
import au.screentime.kid.tamper.isRepeat
import au.screentime.kid.tamper.plusEvent
import au.screentime.kid.tamper.tamperEvent
import au.screentime.kid.usage.LockEvent
import au.screentime.kid.usage.LockEvents
import au.screentime.kid.usage.Recorder
import au.screentime.kid.usage.dayStartMs
import au.screentime.kid.usage.missedStartMs
import au.screentime.kid.usage.missedStretch
import au.screentime.kid.usage.notBeforeMs
import au.screentime.kid.usage.todayInput
import au.screentime.kid.usage.unlockedBefore
import au.screentime.kid.usage.unlockedSince
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The always-on part of the kid app (docs/SPEC.md §12.1, "Foreground service"): records usage segments from the
 * screen and unlock broadcasts, syncs with the server (§8.3), and keeps the notification, the warnings and the main
 * screen up to date (§16.2), and shows the block screen while the engine says the device is locked (§12.1). While the
 * block screen can be seen, or the kid waits for an answer to "Ask for more time" or "I'm the parent", or parent mode is
 * on, or an SOS is on, it also keeps the live channel open (§8.3), so a parent's grant or answer shows within
 * seconds. While parent mode is on (§12.3) the device is not blocked and nothing counts. While an SOS is on (§15)
 * nothing counts either, and [SosController] takes a position and sends it every 30 seconds, screen on or off.
 * A tamper attempt (§14: the clock set by hand, a policy found off, a call stopped while blocked) goes to the server
 * with the next sync and shows the caught screen.
 * Everything runs one at a time on [scope], so the database and the parent mode store see one change after another.
 */
class KidService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private lateinit var clock: TrustedClock
    private lateinit var recorder: Recorder
    private lateinit var segments: RoomSegmentStore
    private lateinit var searchCapture: SearchCapture
    private var accessibilityServicesObserver: ContentObserver? = null
    private lateinit var states: FileStateStore
    private lateinit var syncer: Syncer
    private var updater: AppUpdater? = null
    private var kidSource: KidUpdateSource? = null
    private lateinit var remoteNote: RemoteUpdateNote
    private lateinit var notifier: Notifier
    private lateinit var parentStore: ParentModeStore
    private var parentApi: ParentModeApi? = null
    private lateinit var sos: SosController
    private lateinit var tamper: TamperStore
    private var tamperApi: TamperApi? = null
    private var apps: AppWatcher? = null
    private var kidName = ""
    private var engine: HttpClientEngine? = null
    private var api: ApiClient? = null
    private var live: LiveChannel? = null
    private var liveJob: Job? = null
    private var started = false

    /** [SystemClock.elapsedRealtime] of the last sync, for "every 5 minutes" and "if the last sync is older than 2 minutes". */
    private var lastSyncElapsed = 0L
    private var lastSyncOk = true

    /**
     * The live channel has news (or just connected), or a screen sent something; the loop syncs, so a sync never runs
     * inside the live channel.
     */
    @Volatile
    private var syncWanted = false

    /** One sync at a time: a slow sync that is failing must not overlap the next one. */
    private val syncLock = Mutex()

    /** The conversation as the last fetch left it, oldest first (docs/SPEC.md §12.13). */
    private var lastMessages: List<KidChatMessage> = emptyList()

    /** True until the first fetch after a start, so the conversation the app opens with is never "new" (docs/SPEC.md §12.13). */
    private var firstMessagesFetch = true

    /** The snapshot's `unreadMessages` at the last sync: a change means the conversation moved (docs/SPEC.md §12.13). */
    private var lastUnreadMessages: Int? = null

    /** One fetch at a time, so the news after it (notifications, buzz, cancels) is never doubled. */
    private val messagesLock = Mutex()

    /** The engine said locked at the last run: the block screen is up and nothing counts (docs/SPEC.md §12.1). */
    private var blocked = false

    /** Parent mode was on at the last run: not blocked, and nothing counts (docs/SPEC.md §12.3). */
    private var paused = false

    /** An SOS was on at the last run: nothing counts (docs/SPEC.md §15 step 8). */
    private var sosOn = false

    /** An always-allowed app was in front at the last run: its time does not count (docs/SPEC.md §12.4). */
    private var free = false

    /** Where the device's time was cut when an always-allowed app came to the front. */
    private var freeCutAt: Long? = null

    /**
     * Trusted time counting last started: the service started, or the device stopped being blocked, in parent mode, in
     * an SOS or in an always-allowed app. A missed unlock is never recovered from before it (docs/SPEC.md §12.1).
     */
    private var countingSince = Long.MAX_VALUE

    private lateinit var lockEvents: LockEvents

    /** A tamper attempt was recorded and the kid has not seen the caught screen for it yet. */
    private var caughtWanted = false

    private val warnings = WarningTracker()

    /** Trusted time of the next warning, lock or new period, so the loop wakes up for it (at least once a minute). */
    private var nextCheckAt = 0L

    /** Wakes the loop early, when an unlock or a sync has moved [nextCheckAt], or the live channel has news. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val at = clock.nowMs()
            when (intent.action) {
                Intent.ACTION_USER_PRESENT -> scope.launch { onScreenOn(at, unlocked = true) }
                Intent.ACTION_SCREEN_ON -> scope.launch { onScreenOn(at, unlocked = false) }
                Intent.ACTION_SCREEN_OFF -> scope.launch {
                    recoverQuickLook(at)
                    recorder.stop(at)
                    // A shared device ends parent mode at screen off (docs/SPEC.md §12.8).
                    if (endsParentModeAtScreenOff(states.load()?.state, parentModeOn = paused)) {
                        endParentMode()
                    }
                    sync()
                    giveBackLocationIfDone()
                }
                Intent.ACTION_TIME_CHANGED -> scope.launch { onTimeSet() }
            }
        }
    }

    /** An app was installed or removed (docs/SPEC.md §12.4). A reinstall that replaces it is not news. */
    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            Log.i(TAG, "apps: ${intent.action} ${intent.data?.schemeSpecificPart}")
            // No connection: the network callback syncs when it is back, and the sync sends the list.
            scope.launch {
                if (apps?.send() == false) lastSyncOk = false
                report()
            }
        }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Back online: what an SOS still has to send goes at once, not at the next tick.
            scope.launch { if (!lastSyncOk || sos.pending) sync() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Without Device Owner (Screen Time was just removed) Android refuses this kind of foreground service.
        if (!Policies.isDeviceOwner(this)) {
            stopSelf()
            return
        }
        // A service started with startForegroundService must call startForeground first, even if it stops at once.
        notifier = Notifier(this)
        startForeground(Notifier.STATUS_ID, notifier.starting(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        val enrolment = EnrolmentStore(this).load()
        if (enrolment?.confirmed != true) {
            stopSelf()
            return
        }
        // Again on every start, so an app update gets the policies it added (Lock Task in CARD-033).
        Policies.apply(this)
        searchCapture = SearchCapture(this)
        searchCapture.ensureOn()
        // The sites (docs/SPEC.md §12.10): DNS lookups reach the admin receiver, and Chrome's Secure DNS is off.
        turnOnSites()

        clock = TrustedClock(
            store = PrefsClockStore(this),
            elapsed = SystemClock::elapsedRealtime,
            wall = System::currentTimeMillis,
            bootCount = { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0) },
        )
        parentStore = ParentModeStore(this)
        segments = RoomSegmentStore(KidDatabase.open(this).segments())
        states = FileStateStore(this)
        recorder = Recorder(segments) { UUID.randomUUID().toString() }
        lockEvents = LockEvents(this)
        val http = OkHttp.create()
        val client = ApiClient(enrolment.serverUrl, http, token = { enrolment.deviceToken })
        engine = http
        api = client
        parentApi = ParentModeApi(client)
        sos = SosController(this, clock, SosApi(client))
        tamper = TamperStore(this)
        tamperApi = TamperApi(client)
        apps = AppWatcher(this, client)
        updater = AppUpdater(this, client, enrolment.serverUrl, token = { enrolment.deviceToken }, onReady = notifier::showUpdate)
        remoteNote = RemoteUpdateNote(this)
        val source = KidUpdateSource(
            currentCode = { BuildConfig.VERSION_CODE },
            check = updater!!::checkNow,
            downloaded = updater!!::downloaded,
            download = updater!!::download,
            install = { updater!!.installNow(it) },
            noteAsked = { AskedNote(this).write(System.currentTimeMillis()) },
            sosActive = { sos.pending || sos.active },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        )
        kidSource = source
        KidUpdates.source = source
        // This version may be the update that notice was about.
        notifier.cancelUpdate()
        kidName = enrolment.kidName
        sos.resume()
        syncer = Syncer(client, segments, states, clock, log = { Log.w(TAG, it) })
        live = LiveChannel(
            engine = http,
            url = liveUrl(enrolment.serverUrl),
            token = { enrolment.deviceToken },
            onNews = ::onNews,
            log = { Log.i(TAG, "live: $it") },
        )

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        registerReceiver(packages, packageFilter, Context.RECEIVER_NOT_EXPORTED)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        started = true
        val servicesObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scope.launch { searchCapture.ensureOn() }
            }
        }
        accessibilityServicesObserver = servicesObserver
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false,
            servicesObserver,
        )
        searchCapture.ensureOn()
        KidFirebase.start(this)
        sendToken()

        scope.launch {
            // A segment left open by a crash, a reboot or an update ends where it was last seen.
            recorder.closeOpen()
            countingSince = clock.nowMs()
            if (inUse()) recorder.start(countingSince)
            sync()
            // The conversation starts fresh at every start (docs/SPEC.md §12.13).
            refreshMessages()
            // Android takes one permission back per restart, so with the screen still off the next one goes at once.
            giveBackLocationIfDone()
            while (isActive) {
                // While in use, or in parent mode with the screen on, until the next warning, lock, period or end of
                // parent mode (at least once a minute; in parent mode a sync then if the live channel is down, to see
                // a parent end it). Blocked with the screen on, the same while the live channel is open; while it is
                // down, at least every 30 seconds, to see a parent's grant soon. Otherwise a minute. During an SOS, at
                // least every 30 seconds whatever the screen does, and a sync every 5 minutes (every tick while the
                // live channel is down), so a parent's end or a new schedule still arrives.
                val untilNext = (nextCheckAt - clock.nowMs()).coerceIn(SECOND, MINUTE)
                val normal = when {
                    inUse() -> minOf(untilNext, APP_TICK_MS)
                    // In an always-allowed app: look again soon, so time counts again once the kid leaves it.
                    free && !blocked && screenOn() -> minOf(untilNext, APP_TICK_MS)
                    paused && screenOn() -> untilNext
                    blocked && screenOn() -> if (live?.connected == true) untilNext else minOf(untilNext, BLOCKED_POLL)
                    else -> MINUTE
                }
                val wait = if (sos.active) minOf(normal, SOS_TICK_MS) else normal
                // Woken early: sync if the live channel asked for it, then work out the wait again.
                if (withTimeoutOrNull(wait) { wake.receive() } != null) {
                    if (syncWanted) sync()
                    continue
                }
                if (sos.active) sos.tick()
                when {
                    inUse() -> {
                        apps?.tick()
                        // In use with nothing open: the unlock was missed. Start where Android says it was.
                        if (segments.open() == null) recoverMissedStart("check")
                        recorder.tick(clock.nowMs())
                        if (SystemClock.elapsedRealtime() - lastSyncElapsed >= 5 * MINUTE) sync() else report()
                    }
                    free && !blocked && screenOn() -> {
                        apps?.tick()
                        if (SystemClock.elapsedRealtime() - lastSyncElapsed >= 5 * MINUTE) sync() else report()
                    }
                    blocked && screenOn() -> if (live?.connected == true) report() else sync()
                    paused && screenOn() -> if (live?.connected == true) report() else sync()
                    sosOn -> {
                        val recent = SystemClock.elapsedRealtime() - lastSyncElapsed < 5 * MINUTE
                        if (live?.connected == true && recent) report() else sync()
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) return START_STICKY
        when (intent?.action) {
            // A start: the app, the setup screen or Android after a reboot. The policies were just applied again.
            null -> scope.launch { checkPolicies() }
            // A screen just sent something (docs/SPEC.md §16.2): sync soon, so the next snapshot shows it.
            ACTION_SYNC -> {
                syncWanted = true
                wake.trySend(Unit)
            }
            // A push frame (docs/SPEC.md §10, CARD-034b): the same news as a WebSocket frame.
            ACTION_PUSH -> intent.getStringExtra(EXTRA_FRAME)?.let { Log.i(TAG, "push: news"); onNews(it) }
            // The FCM token changed: send it to the server (docs/SPEC.md §10, CARD-034b).
            ACTION_PUSH_TOKEN -> sendToken()
            ACTION_PARENT_CODE -> {
                val minutes = intent.getIntExtra(EXTRA_MINUTES, 0).takeIf { it > 0 }
                scope.launch { startWithCode(minutes) }
            }
            ACTION_END_PARENT_MODE -> scope.launch { endParentMode() }
            ACTION_SOS_START -> scope.launch {
                sos.start()
                StatusHub.sosCountdown.value = null
                report()
            }
            ACTION_SOS_END -> scope.launch {
                sos.endByKid()
                report()
            }
            ACTION_CALL_BLOCKED -> scope.launch { onTamper(DeviceEventKind.TAMPER_CALL_BLOCKED) }
            // **Update now** in the update notice: install the downloaded version now, screen on or not.
            ACTION_UPDATE_NOW -> scope.launch {
                Log.i(TAG, "update: asked to install now")
                updater?.askNow()
                updater?.tick(screenOn(), sos.pending || sos.active)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (started) {
            unregisterReceiver(screen)
            unregisterReceiver(packages)
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        }
        accessibilityServicesObserver?.let(contentResolver::unregisterContentObserver)
        accessibilityServicesObserver = null
        scope.cancel()
        live?.close()
        api?.close()
        engine?.close()
        super.onDestroy()
    }

    private fun screenOn(): Boolean = getSystemService(PowerManager::class.java).isInteractive

    /**
     * The screen is on and unlocked, not blocked by us, not in parent mode and no SOS: counting (docs/SPEC.md §3, Q19,
     * §12, §15).
     */
    private fun inUse(): Boolean =
        screenOn() && !getSystemService(KeyguardManager::class.java).isKeyguardLocked && !blocked && !paused && !sosOn && !free

    private fun inLockTask(): Boolean =
        getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE

    /** The screen came on ([unlocked] false) or Android said the kid unlocked it ([unlocked] true, USER_PRESENT). */
    private suspend fun onScreenOn(at: Long, unlocked: Boolean) {
        showCaughtIfWanted()
        val stale = !lastSyncOk || SystemClock.elapsedRealtime() - lastSyncElapsed >= 2 * MINUTE
        if (blocked || paused || sosOn) {
            // The block screen comes back up through report(); a fresh sync may bring a grant, or the end of parent
            // mode.
            if (stale) sync() else report()
            return
        }
        if (segments.open() != null) return
        if (!inUse()) {
            // Unlocked, yet Android still says the lock screen is up (seen on Riley's tablet and Pixel, 25 Nov 2026):
            // look again shortly. The check while in use and the screen off catch it too, from Android's own events.
            if (unlocked && !free && screenOn() && getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                Log.i(TAG, "unlock: the lock screen still looks up, looking again in ${UNLOCK_RETRY_MS / SECOND}s")
                scope.launch {
                    delay(UNLOCK_RETRY_MS)
                    if (inUse() && segments.open() == null) {
                        recoverMissedStart("after unlock")
                        report()
                    }
                }
            }
            return
        }
        // Screen on without a lock screen, or the unlock after it: only one segment either way.
        recorder.start(at)
        if (stale) sync() else report()
    }

    /**
     * In use and counting, but nothing is open: the unlock was missed (docs/SPEC.md §12.1). Starts the segment where
     * Android's events say the device was unlocked, not before counting started or the last segment ended, else now.
     */
    private suspend fun recoverMissedStart(why: String) {
        val now = clock.nowMs()
        val notBefore = notBeforeMs(countingSince, segments.since(now - RECENT_MS))
        val since = unlockedSince(lockEventsUntil(now))
        val at = missedStartMs(since, notBefore, now)
        val note = if (since == null) ", Android gave no unlock" else ""
        Log.i(TAG, "unlock: missed ($why), counting from ${(now - at) / SECOND}s ago$note")
        recorder.start(at)
    }

    /**
     * The screen went off at [offAt] with nothing open while counting: a look too short for the check while in use
     * (docs/SPEC.md §12.1). Opens the missed stretch from Android's unlock, so the screen off closes it.
     */
    private suspend fun recoverQuickLook(offAt: Long) {
        if (blocked || paused || sosOn || free || segments.open() != null) return
        val notBefore = notBeforeMs(countingSince, segments.since(offAt - RECENT_MS))
        val stretch = missedStretch(unlockedBefore(lockEventsUntil(offAt), offAt), notBefore, offAt) ?: return
        Log.i(TAG, "unlock: missed (screen off), counting ${(stretch.second - stretch.first) / SECOND}s")
        recorder.start(stretch.first)
    }

    /**
     * Android's screen and lock screen events of the last [LOCK_LOOKBACK_MS], up to a second after [untilMs], moved
     * from the device clock to the trusted clock.
     */
    private fun lockEventsUntil(untilMs: Long): List<LockEvent> {
        val wallNow = System.currentTimeMillis()
        val offset = clock.nowMs() - wallNow
        return lockEvents.read(wallNow - LOCK_LOOKBACK_MS, wallNow + SECOND)
            .map { it.copy(atMs = it.atMs + offset) }
            .filter { it.atMs <= untilMs + SECOND }
    }

    /**
     * Location is held only during an SOS (docs/SPEC.md §15). Once one has ended and everything is sent, or after an
     * update from a version that held it all the time, it is given back, here with the screen off: Android stops the
     * process when a permission is taken away, and starts the service again (it is sticky, and the restart is logged).
     */
    private suspend fun giveBackLocationIfDone() {
        if (sos.pending || screenOn() || !Policies.holdsLocation(this)) return
        // The open segment ended at screen off and the sync above sent it; nothing is lost by stopping now.
        Policies.takeBackLocation(this)
    }

    /** The phone's clock was set. Trusted time does not move; set more than 2 minutes away from it is an attempt. */
    private suspend fun onTimeSet() {
        if (!clock.isAnchored) return
        val offsetMin = clockJumpMin(System.currentTimeMillis(), clock.nowMs()) ?: return
        onTamper(DeviceEventKind.TAMPER_CLOCK, mapOf("offsetMin" to "$offsetMin"))
    }

    /**
     * The sites (docs/SPEC.md §12.10): network logging, so DNS lookups reach the admin receiver (it keeps them
     * in `kid.db`), and Chrome's managed configuration, so its Secure DNS can never hide lookups.
     */
    private fun turnOnSites() {
        val dpm = getSystemService(DevicePolicyManager::class.java)
        val admin = KidDeviceAdminReceiver.component(this)
        if (!dpm.isNetworkLoggingEnabled(admin)) {
            dpm.setNetworkLoggingEnabled(admin, true)
            Log.i(TAG, "sites: network logging on")
        }
        dpm.setApplicationRestrictions(admin, "com.android.chrome", Bundle().apply { putString("DnsOverHttpsMode", "off") })
        Log.i(TAG, "sites: chrome policy {DnsOverHttpsMode=${dpm.getApplicationRestrictions(admin, "com.android.chrome").getString("DnsOverHttpsMode")}}")
    }

    /** Device Owner policies found off and turned on again (see [Policies.apply]). */
    private suspend fun checkPolicies() {
        val missing = Policies.takeMissing(this)
        if (missing.isEmpty()) return
        onTamper(DeviceEventKind.TAMPER_POLICY, mapOf("missing" to missing.joinToString(",").take(200)))
    }

    /**
     * A tamper attempt (docs/SPEC.md §14): it is queued for the server and the kid sees the caught screen, now or when
     * they next unlock. The same kind again within a minute is the same attempt and is only logged.
     */
    private suspend fun onTamper(kind: DeviceEventKind, payload: Map<String, String> = emptyMap()) {
        val now = clock.nowMs()
        if (isRepeat(tamper.lastAt(kind), now)) {
            Log.i(TAG, "tamper: ${kind.wire} again")
            return
        }
        tamper.setLastAt(kind, now)
        tamper.saveQueue(tamper.queue().plusEvent(tamperEvent(UUID.randomUUID().toString(), kind, now, payload)))
        Log.i(TAG, "tamper: ${kind.wire}")
        caughtWanted = true
        showCaughtIfWanted()
        sync()
    }

    /** The caught screen, if one is wanted and the kid can see it: screen on and unlocked. Never over an SOS. */
    private fun showCaughtIfWanted() {
        if (!caughtWanted || !screenOn() || getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        caughtWanted = false
        if (sos.active) return
        val status = StatusHub.status.value
        val showing = StatusHub.caught.value != null
        val name = status?.kidName ?: kidName
        StatusHub.caught.value = caughtLine(tamper.nextCaught(), name, status?.parentNames.orEmpty())
        Log.i(TAG, "tamper: caught screen")
        if (!showing) CaughtActivity.show(this)
    }

    /**
     * News from the live channel or from FCM (docs/SPEC.md §10, CARD-034b): the same frame either way. A grant shows
     * on the answers channel before the rest, so a parent's change of time is never missed while the socket is down.
     */
    private fun onNews(frame: String?) {
        val shared = states.load()?.state?.kid?.kind == KidKind.SHARED
        frame?.let(::grantNewsOf)?.let { grantText(it, shared) }?.let(notifier::showGrant)
        frame?.let(::answerOf)?.let(::onAnswer)
        // A parent's message, or a read or an answer on another device (docs/SPEC.md §12.13): fetch the conversation again.
        if (frame != null && messagesChangedOf(frame)) scope.launch { refreshMessages() }
        frame?.let(::parentModeNewsOf)?.let {
            Log.i(TAG, "parent mode: news active=${it.active}")
            StatusHub.parentModeNews.value = it
        }
        frame?.let(::sosNewsOf)?.let { news ->
            scope.launch {
                sos.onNews(news)
                report()
            }
        }
        syncWanted = true
        wake.trySend(Unit)
    }

    /** A parent answered "Ask for more time": the screens show it for 4 seconds, and a heads-up says it too. */
    private fun onAnswer(answer: Answer) {
        Log.i(TAG, "answer: approved=${answer.approved} minutes=${answer.minutes}")
        StatusHub.answer.value = answer
        notifier.showAnswer(answer)
    }

    /**
     * Send this app's FCM token to the server (docs/SPEC.md §10, CARD-034b). A failure is logged (never the token)
     * and dropped: the next start sends it again.
     */
    private fun sendToken() {
        KidFirebase.token { token ->
            scope.launch {
                try {
                    api?.putDevicePushToken(PushTokenPut(token))
                    Log.i(TAG, "push: token sent")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "push: token not sent: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /** The parent code was right and a parent picked how long (docs/SPEC.md §12.3): parent mode starts here and now. */
    private suspend fun startWithCode(minutes: Int?) {
        val local = parentStore.load()
        parentStore.save(local.copy(code = CodeSession(UUID.randomUUID().toString(), minutes, clock.nowMs())))
        Log.i(TAG, "parent mode: started with the code for ${minutes?.let { "$it min" } ?: "until ended"}")
        sync()
    }

    /** **End now**, on the main screen or the notification. */
    private suspend fun endParentMode() {
        parentStore.save(parentStore.load().copy(endedAtMs = clock.nowMs(), endReported = false))
        Log.i(TAG, "parent mode: ended on this device")
        sync()
    }

    private suspend fun sync() {
        syncLock.withLock {
            // This sync also brings whatever the live channel announced.
            syncWanted = false
            // What the server must hear about parent mode goes first, so the snapshot after it shows it.
            val local = parentStore.load()
            if (local.pending) parentApi?.let { parentStore.save(it.flush(local, clock.nowMs())) }
            // And whatever an SOS still has to send, and the tamper attempts.
            if (sos.pending) sos.tick()
            sendTamper()
            apps?.send()
            states.load()?.let { apps?.sendUsage(it.state) }
            sendSites()
            sendSearches()
            val ok = syncer.sync()
            lastSyncElapsed = SystemClock.elapsedRealtime()
            lastSyncOk = ok
            // A changed unreadMessages means the conversation moved (docs/SPEC.md §12.13). The first sync after a
            // start only records it: the start refresh above is the first fetch.
            if (ok) {
                val unread = states.load()?.state?.unreadMessages
                if (lastUnreadMessages != null && unread != lastUnreadMessages) refreshMessages()
                lastUnreadMessages = unread
            }
            if (ok) updater?.tick(screenOn(), sos.pending)
            if (ok) actOnRemoteUpdate()
            if (ok) {
                segments.prune(clock.nowMs() - KEEP_DAYS * 24 * 60 * MINUTE)
            } else {
                recorder.markOffline()
            }
        }
        report()
    }

    /**
     * Fetches the conversation (docs/SPEC.md §12.13), then shows what changed: a heads-up for every new unread
     * parent message while the device is not blocked, one buzz on a blocked phone, and the notifications finished by
     * a read or an answer. The first fetch after a start shows nothing.
     */
    private suspend fun refreshMessages() {
        messagesLock.withLock {
            val before = lastMessages
            val first = firstMessagesFetch
            // A fetch that did not reach the server keeps the first-fetch flag, so the conversation the app opens
            // with is never "new" once it finally arrives (docs/SPEC.md §12.13).
            if (!ServerKidMessages.refresh(this)) return@withLock
            val after = ServerKidMessages.messages.value
            firstMessagesFetch = false
            lastMessages = after
            val fresh = newParentMessages(before, after, first).filter { it.readAt == null }
            // The first fetch after a start still shows what came while the phone was off or the app was stopped:
            // a notification only, never a buzz (docs/SPEC.md §12.13).
            val missed = if (first) missedParentMessages(after, Instant.now(), notifier.messageTags()) else emptyList()
            Log.i(TAG, "messages: ${after.size} fetched, ${fresh.size} new, ${missed.size} missed, first=$first blocked=$blocked")
            if (!blocked) (missed + fresh).forEach(notifier::showParentMessage)
            if (shouldBuzz(StatusHub.status.value?.deviceWord ?: "phone", blocked, screenOn(), fresh)) buzz()
            notificationsToCancel(notifier.messageTags(), after).forEach(notifier::cancelMessage)
        }
    }

    /** One 300 ms buzz for a parent's new message on a locked phone (docs/SPEC.md §12.13), the API [Notifier.showWarning] uses. */
    private fun buzz() {
        getSystemService(VibratorManager::class.java).defaultVibrator
            .vibrate(VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** A parent's remote "Update now" from the snapshot (docs/SPEC.md §12.11): the CARD-071 manual path, once per request, never during an SOS. */
    private suspend fun actOnRemoteUpdate() {
        val request = states.load()?.state?.appUpdate?.valueOrNull ?: return
        val action = remoteUpdateAction(request.versionCode, request.requestedAt, BuildConfig.VERSION_CODE, remoteNote.read(), sos.pending || sos.active)
        when (action) {
            RemoteUpdateAction.NOTHING -> return
            RemoteUpdateAction.WAIT -> { Log.i(TAG, "update: remote request ${request.versionCode} waits for the SOS"); return }
            RemoteUpdateAction.ACT -> Unit
        }
        val updater = updater ?: return
        // The file first: on mobile data too, because a parent asked (the offer is fetched with the same check the sheet uses).
        val offer = try { updater.checkNow() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "update: remote check failed: $e"); return }
        if (offer == null || offer.versionCode != request.versionCode) {
            Log.w(TAG, "update: remote request ${request.versionCode} is not offered now"); return
        }
        // The CARD-071 manual path, with the remote note instead of update_asked_at (the app must not reopen).
        val handledAtMs = Instant.parse(request.requestedAt).toEpochMilli()
        kidSource?.updateForRequest(offer) { remoteNote.write(handledAtMs) }
    }

    /** Sends the tamper events in the queue. An attempt recorded while they were on the way stays for the next sync. */
    private suspend fun sendTamper() {
        val queued = tamper.queue()
        if (queued.isEmpty()) return
        val sent = tamperApi?.flush(queued).orEmpty().map { it.id }.toSet()
        if (sent.isEmpty()) return
        tamper.saveQueue(tamper.queue().filterNot { it.id in sent })
        Log.i(TAG, "tamper: ${sent.size} sent")
    }

    /**
     * The sites (docs/SPEC.md §12.10): after the usage, the stored DNS lookups go to the server, oldest first,
     * 1,000 at a time, at most 10 calls per sync. A failure keeps them for the next sync.
     */
    private suspend fun sendSites() {
        val client = api ?: return
        val dao = KidDatabase.open(this).siteLookups()
        val (sent, received) = uploadLookups(
            oldest = dao::oldest,
            send = { batch ->
                client.postDeviceSiteLookups(
                    SiteLookupsUpload(batch.map { SiteLookupIn(Instant.ofEpochMilli(it.atMs).toString(), it.host, it.pkg) }),
                ).received
            },
            delete = dao::delete,
            onFailure = { n, e -> Log.w(TAG, "sites: $n not sent: ${e.javaClass.simpleName}") },
        )
        if (sent > 0) Log.i(TAG, "sites: sent $sent ($received new)")
    }

    /** Sends the oldest changed searches after the site lookups, at most 500 rows and 10 calls per sync. */
    private suspend fun sendSearches() {
        val client = api ?: return
        val store = RoomSearchStore(KidDatabase.open(this).searches())
        var calls = 0
        var sent = 0
        var received = 0
        while (calls < 10) {
            val batch = store.pending(500)
            if (batch.isEmpty() && calls > 0) break
            val capture = searchCapture.ensureOn()
            val rows = batch.map { row ->
                val engine = when (row.engine) {
                    "google" -> SearchEngine.GOOGLE
                    "bing" -> SearchEngine.BING
                    "duckduckgo" -> SearchEngine.DUCKDUCKGO
                    "youtube" -> SearchEngine.YOUTUBE
                    else -> throw IllegalStateException("unknown search engine")
                }
                SearchIn(
                    Instant.ofEpochMilli(row.atMs).toString(),
                    Instant.ofEpochMilli(row.lastAtMs).toString(),
                    row.count,
                    engine,
                    row.query,
                    row.packageName,
                )
            }
            try {
                val answer = client.postDeviceSearches(
                    SearchesUpload(
                        if (capture) SearchesUploadCapture.ON else SearchesUploadCapture.OFF,
                        rows,
                    ),
                )
                batch.forEach { store.markSent(it) }
                sent += batch.size
                received += answer.received
                calls++
                if (batch.isEmpty()) break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "searches: ${batch.size} not sent: ${e.javaClass.simpleName}")
                break
            }
        }
        store.prune(clock.nowMs() - 10 * MINUTE)
        Log.i(TAG, "searches: sent $sent, received $received, capture ${if (searchCapture.isOn()) "on" else "off"}")
    }

    /**
     * Runs the engine and shows what it says: the notification, a warning when one is due (only while in use), the
     * main screen through [StatusHub], the block screen, the live channel, and the log (`adb logcat -s KidService`).
     * Becoming locked ends the open segment; becoming unlocked starts one if the device is in use.
     */
    private suspend fun report() {
        val now = clock.nowMs()
        nextCheckAt = now + MINUTE
        val cached = states.load() ?: return
        val own = segments.since(dayStartMs(cached.state, now))
        val result = evaluate(todayInput(cached.state, own, now))
        val serverTimeMs = OffsetDateTime.parse(cached.state.serverTime).toInstant().toEpochMilli()
        val parentMode = parentModeNow(cached.state.parentMode, serverTimeMs, parentStore.load(), now)
        val status = kidStatus(cached.state, result, now, lastSyncOk, SystemClock.elapsedRealtime(), parentMode)
        sos.onSnapshot(cached.state, serverTimeMs)

        // Counting stops when the device becomes blocked, parent mode starts, an SOS starts or an always-allowed app
        // comes to the front, and starts again after all four.
        val wasCounting = !blocked && !paused && !sosOn && !free
        val wasOtherwiseCounting = !blocked && !paused && !sosOn
        val wasFree = free
        blocked = status.locked
        if (paused != (parentMode != null)) Log.i(TAG, "parent mode: ${if (parentMode != null) "on" else "off"}")
        paused = parentMode != null
        // A parent may use adb while parent mode is on (docs/SPEC.md §12.1).
        Policies.allowDebugging(this, paused)
        if (sosOn != sos.active) Log.i(TAG, "sos: ${if (sos.active) "on" else "off"}")
        sosOn = sos.active
        if (apps?.usageAccessLost() == true) onTamper(DeviceEventKind.TAMPER_POLICY, mapOf("missing" to "usage_access"))
        val appsNow = apps?.applyBlocks(cached.state, paused)
        if (appsNow != null) {
            StatusHub.appLimits.value = appsNow.limits
            appsNow.news.forEach {
                Log.i(TAG, "apps: told the kid: $it")
                notifier.showAppLimit(it)
            }
        }
        // Always-allowed apps (docs/SPEC.md §12.4): their time never counts. The block screen offers them only while
        // time is up, never from bedtime to wake-up, and only they may run in Lock Task then.
        val front = appsNow?.freeFront ?: au.screentime.kid.apps.FreeFront(null, null)
        free = front.sinceMs != null
        if (free != wasFree) Log.i(TAG, "apps: always-allowed app ${if (free) "in front" else "left"}")
        val outOfTime = status.lockReason == LockReason.OUT_OF_TIME
        val offered = if (outOfTime) appsNow?.free.orEmpty() else emptyMap()
        StatusHub.freeApps.value = offered.map { FreeApp(it.key, it.value) }.sortedBy { it.label.lowercase() }
        Policies.allowInLockTask(this, offered.keys)

        val otherwiseCounting = !blocked && !paused && !sosOn
        val counting = otherwiseCounting && !free
        if (wasCounting && !counting) {
            // Only an always-allowed app came to the front: the time stops where it did, not when the service looked.
            val at = if (otherwiseCounting) cutAt(front.sinceMs, now, segments.open()?.startedAtMs ?: now) else now
            if (otherwiseCounting) freeCutAt = at
            recorder.stop(at)
        }
        if (!wasCounting && counting) {
            // Only the always-allowed app left: the time starts again where it did.
            val at = if (wasFree && wasOtherwiseCounting) cutAt(front.endedMs, now, freeCutAt ?: now) else now
            // A missed unlock is never recovered from before this.
            countingSince = at
            if (inUse()) recorder.start(at)
        }

        StatusHub.status.value = status
        showCaughtIfWanted()
        // The block screen closes itself when StatusHub says unlocked. While the caught screen is up, it waits:
        // showing it would close the caught screen, which sits on top of it. While time is up it also stays down for an
        // always-allowed app the kid opened from it, which runs in Lock Task.
        val openedJustNow = StatusHub.freeOpenedAt.value?.let { SystemClock.elapsedRealtime() - it < FREE_OPEN_GRACE_MS } == true
        val inFreeApp = outOfTime && ((free && inLockTask()) || openedJustNow)
        if (blocked && screenOn() && StatusHub.caught.value == null && !inFreeApp) BlockActivity.show(this)
        updateLive(waiting = status.pendingMinutes != null || StatusHub.parentModeAsked.value)
        notifier.showStatus(status, now, StatusHub.sos.value)
        if (status.locked) {
            notifier.cancelWarning()
        } else if (inUse()) {
            warnings.check(status)?.let { notifier.showWarning(status, it) }
        }
        nextCheckAt = nextCheckAtMs(status, now)
        // An app in front that is about to use up its limit: look again when it should run out.
        appsNow?.nextLimitMs?.let { nextCheckAt = minOf(nextCheckAt, now + it) }
        wake.trySend(Unit)
        Log.i(
            TAG,
            "pool=${cached.state.device.pool.wire} used=${result.usedSec}s remaining=${result.remainingSec}s " +
                "left=${status.leftSec}s locked=${status.locked} parentMode=$paused sos=$sosOn online=$lastSyncOk " +
                "segments=${own.size}",
        )
    }

    /**
     * The live channel is open only while the screen is on and something may come: blocked (docs/SPEC.md §8.3),
     * [waiting] for an answer to "Ask for more time" or "I'm the parent", in parent mode (a parent may end it), or
     * during an SOS (a parent's "I'm on it"). Otherwise FCM covers the rest (CARD-034b).
     */
    private fun updateLive(waiting: Boolean) {
        val channel = live ?: return
        val want = screenOn() && (blocked || waiting || paused || sosOn)
        if (want && liveJob == null) {
            Log.i(TAG, "live: started")
            liveJob = scope.launch { channel.run() }
        } else if (!want && liveJob != null) {
            Log.i(TAG, "live: stopped")
            liveJob?.cancel()
            liveJob = null
        }
    }

    companion object {
        private const val TAG = "KidService"
        private const val SECOND = 1_000L
        private const val MINUTE = 60_000L

        /** How often a blocked device with the screen on asks the server for news while the live channel is down. */
        private const val BLOCKED_POLL = 30_000L

        /** How often usage events are read while in use: a first use shows within this (docs/SPEC.md §12.4). */
        private const val APP_TICK_MS = 30_000L

        /** How long after an unlock that Android still showed as locked the service looks again. */
        private const val UNLOCK_RETRY_MS = 2_000L

        /** How far back Android's screen and lock screen events are read for a missed unlock. */
        private const val LOCK_LOOKBACK_MS = 12 * 60 * MINUTE

        /** Segments this recent can hold the end a recovered segment must not start before. */
        private const val RECENT_MS = 24 * 60 * MINUTE

        /** How long the block screen stays down after the kid opens an always-allowed app from it. */
        private const val FREE_OPEN_GRACE_MS = 5_000L

        /** Sent segments are kept this long, then forgotten (docs/SPEC.md §8.3, offline buffer). */
        private const val KEEP_DAYS = 30L

        private const val ACTION_SYNC = "au.screentime.kid.action.SYNC"
        private const val ACTION_PUSH = "au.screentime.kid.action.PUSH"
        private const val EXTRA_FRAME = "frame"
        private const val ACTION_PUSH_TOKEN = "au.screentime.kid.action.PUSH_TOKEN"
        private const val ACTION_PARENT_CODE = "au.screentime.kid.action.PARENT_CODE"
        private const val EXTRA_MINUTES = "minutes"

        /** **End now** in the notification uses it too. */
        const val ACTION_END_PARENT_MODE = "au.screentime.kid.action.END_PARENT_MODE"

        private const val ACTION_SOS_START = "au.screentime.kid.action.SOS_START"
        private const val ACTION_SOS_END = "au.screentime.kid.action.SOS_END"
        private const val ACTION_CALL_BLOCKED = "au.screentime.kid.action.CALL_BLOCKED"

        /** **Update now** in the update notice uses it. */
        const val ACTION_UPDATE_NOW = "au.screentime.kid.action.UPDATE_NOW"

        fun start(context: Context) {
            if (!Policies.isDeviceOwner(context)) return
            context.startForegroundService(Intent(context, KidService::class.java))
        }

        /** From a screen of the app, which is in front: sync as soon as the service can. */
        fun syncSoon(context: Context) {
            context.startService(Intent(context, KidService::class.java).setAction(ACTION_SYNC))
        }

        /** A push frame, handed to the service like a WebSocket frame (docs/SPEC.md §10, CARD-034b). */
        fun push(context: Context, frame: String) {
            if (!Policies.isDeviceOwner(context)) return
            context.startForegroundService(
                Intent(context, KidService::class.java).setAction(ACTION_PUSH).putExtra(EXTRA_FRAME, frame),
            )
        }

        /** The FCM token changed: send it to the server (docs/SPEC.md §10, CARD-034b). */
        fun newToken(context: Context) {
            if (!Policies.isDeviceOwner(context)) return
            context.startForegroundService(Intent(context, KidService::class.java).setAction(ACTION_PUSH_TOKEN))
        }

        /** After a right parent code: parent mode for [minutes], or until ended when null. */
        fun startParentMode(context: Context, minutes: Int?) {
            context.startService(
                Intent(context, KidService::class.java)
                    .setAction(ACTION_PARENT_CODE)
                    .putExtra(EXTRA_MINUTES, minutes ?: 0),
            )
        }

        /** **End now** on the main screen. */
        fun endParentMode(context: Context) {
            context.startService(Intent(context, KidService::class.java).setAction(ACTION_END_PARENT_MODE))
        }

        /** The SOS countdown finished: the SOS starts (docs/SPEC.md §15). */
        fun startSos(context: Context) {
            context.startService(Intent(context, KidService::class.java).setAction(ACTION_SOS_START))
        }

        /** The kid held **I'm safe**. */
        fun endSos(context: Context) {
            context.startService(Intent(context, KidService::class.java).setAction(ACTION_SOS_END))
        }

        /** [CallGuard][au.screentime.kid.calls.CallGuard] stopped a call while blocked: a tamper attempt. */
        fun callBlocked(context: Context) {
            context.startService(Intent(context, KidService::class.java).setAction(ACTION_CALL_BLOCKED))
        }
    }
}
