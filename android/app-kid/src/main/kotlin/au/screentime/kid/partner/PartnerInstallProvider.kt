package au.screentime.kid.partner

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import au.screentime.kid.admin.Policies
import au.screentime.kid.status.StatusHub
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "PartnerInstall"

/**
 * Lets the family's own apps ([PARTNER_APPS]) update themselves with one tap (docs/SPEC.md §12.1). Android's own
 * installer was found not to work on a real kid's device outside parent mode; as Device Owner the kid app does without it.
 *
 * Any app can call this, so nothing the caller says is trusted: Android names the caller, and the file is copied here
 * and checked from that copy before it is installed. It only answers `call("install")`; it holds no data.
 */
class PartnerInstallProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "install") return null
        val context = context!!
        // Checked by Android against the caller's uid.
        val caller = callingPackage
        // From here on as the kid app itself, which may read packages and install.
        val identity = Binder.clearCallingIdentity()
        val reason = try {
            @Suppress("DEPRECATION")
            install(context, caller, extras?.getParcelable("apk"))
        } catch (e: Exception) {
            Log.w(TAG, "partner: $caller failed: $e")
            "failed"
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
        if (reason != null) Log.w(TAG, "partner: $caller not updated: $reason")
        return Bundle().apply {
            putBoolean("installed", reason == null)
            putString("reason", reason)
        }
    }

    /** Null when installed, else why not. One at a time: the copy has one place. */
    @Synchronized
    private fun install(context: Context, callerName: String?, apk: ParcelFileDescriptor?): String? {
        if (!Policies.isDeviceOwner(context)) return "not Device Owner"
        val pm = context.packageManager
        val caller = callerName?.takeIf { it in PARTNER_APPS }?.let {
            signedApp(pm.getPackageInfo(it, PackageManager.GET_SIGNING_CERTIFICATES))
        } ?: return refusal(null, null)
        if (apk == null) return refusal(caller, null)

        val copy = File(File(context.cacheDir, "partner").apply { mkdirs() }, "app.apk")
        try {
            ParcelFileDescriptor.AutoCloseInputStream(apk).use { from -> copy.outputStream().use { from.copyTo(it) } }
            val file = pm.getPackageArchiveInfo(copy.path, PackageManager.GET_SIGNING_CERTIFICATES)?.let(::signedApp)
            refusal(caller, file)?.let { return it }
            Log.i(TAG, "partner: updating ${caller.packageName} ${caller.versionCode} to ${file!!.versionCode}")
            val status = commit(context, copy, caller.packageName)
            if (status != PackageInstaller.STATUS_SUCCESS) return "Android said $status"
        } finally {
            copy.delete()
        }
        Log.i(TAG, "partner: updated ${caller.packageName}")
        reopen(context, caller.packageName)
        return null
    }

    /** Installs [file] as an update of [packageName] and waits for Android's answer. */
    private fun commit(context: Context, file: File, packageName: String): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(packageName)
        val id = installer.createSession(params)
        val answer = CompletableFuture<Int>()
        waiting[id] = answer
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val done = PendingIntent.getBroadcast(
                    context,
                    id,
                    Intent(context, PartnerResultReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(done.intentSender)
            }
            val status = answer.get(ANSWER_WITHIN_S, TimeUnit.SECONDS)
            // Android wants to ask someone: that screen does not work here, so drop it.
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) installer.abandonSession(id)
            return status
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        } finally {
            waiting.remove(id)
        }
    }

    /** Back to the app the kid was in. Android lets a Device Owner start it from the background. */
    private fun reopen(context: Context, packageName: String) {
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val sos = StatusHub.sos.value != null || StatusHub.sosCountdown.value != null
        if (!mayReopen(screenOn, StatusHub.status.value?.locked == true, sos)) return
        val open = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
        runCatching { context.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(TAG, "partner: could not reopen $packageName: $it") }
    }

    private fun signedApp(info: PackageInfo): SignedApp = SignedApp(
        info.packageName,
        info.longVersionCode,
        info.signingInfo?.apkContentsSigners.orEmpty().map { sha256(it.toByteArray()) }.toSet(),
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    internal companion object {
        const val ANSWER_WITHIN_S = 90L

        /** Installs waiting for Android's answer, by session. */
        val waiting = ConcurrentHashMap<Int, CompletableFuture<Int>>()
    }
}

/** Android's answer to an install [PartnerInstallProvider] is waiting for. */
class PartnerResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i(TAG, "partner: install said $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        PartnerInstallProvider.waiting[id]?.complete(status)
    }
}
