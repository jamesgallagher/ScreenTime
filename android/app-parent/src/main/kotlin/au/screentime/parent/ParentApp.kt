package au.screentime.parent

import android.app.Application
import android.os.SystemClock
import au.screentime.parent.auth.PrefsTokenStore
import au.screentime.parent.auth.Session
import au.screentime.parent.inbox.Messages
import au.screentime.parent.inbox.ServerMessages
import au.screentime.parent.push.Push
import au.screentime.parent.push.createChannels
import au.screentime.parent.update.ParentUpdater
import au.screentime.parent.kids.RemoteUpdates
import au.screentime.parent.kids.ServerDeviceUpdates
import au.screentime.parent.reports.Reports
import au.screentime.parent.reports.ServerReports
import au.screentime.parent.update.ParentUpdates
import io.ktor.client.engine.okhttp.OkHttp

/**
 * The parent app (docs/SPEC.md §16.4). It makes the one [Session] every screen uses.
 */
class ParentApp : Application() {
    lateinit var session: Session
        private set

    override fun onCreate() {
        super.onCreate()
        session = Session(BuildConfig.SERVER, OkHttp.create(), PrefsTokenStore(this), SystemClock::elapsedRealtime)
        Push.start(this)
        createChannels(this)
        // The app's own updates (docs/SPEC.md §12.7): it checks and downloads by itself, and installs on a tap.
        ParentUpdates.source = ParentUpdater(this, session)
        // The device row's Update now (docs/SPEC.md §12.11): ask the server for this device's update.
        RemoteUpdates.source = ServerDeviceUpdates(session)
        // The Reports tab (docs/SPEC.md §12.9): the real Apps, Websites and Searches reports from the server.
        Reports.source = ServerReports(session)
        // Messages both ways (docs/SPEC.md §12.13): real conversations, quick replies and seen state.
        ServerMessages.session = session
        Messages.source = ServerMessages
    }
}
