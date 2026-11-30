package au.screentime.kid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.VibrationEffect
import android.os.VibratorManager
import au.screentime.kid.MainActivity
import au.screentime.kid.OPEN_MESSAGES
import au.screentime.kid.R
import au.screentime.kid.ask.answerText
import au.screentime.kid.live.Answer
import au.screentime.kid.messages.KidChatMessage
import au.screentime.kid.sos.SosView
import au.screentime.kid.status.KidStatus
import au.screentime.kid.status.Warning
import au.screentime.kid.status.warningText
import au.screentime.kid.status.warningTitle

/**
 * The kid app's notifications (docs/SPEC.md §16.2): the silent status notification of the foreground service (with
 * **End now** while parent mode is on), the heads-up warnings before a lock, and a parent's answer to "Ask for more
 * time".
 */
class Notifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, "Screen Time", NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(WARNING_CHANNEL, "Time warnings", NotificationManager.IMPORTANCE_HIGH).apply {
                // Heads-up without a sound; the phone buzzes itself at the second warning.
                setSound(null, null)
                enableVibration(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(ANSWER_CHANNEL, "Answers from your parents", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    /** Opens the main screen. */
    private val openApp: PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Ends parent mode through the service. */
    private val endParentMode: PendingIntent = PendingIntent.getService(
        context,
        1,
        Intent(context, KidService::class.java).setAction(KidService.ACTION_END_PARENT_MODE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** What the service shows before the first sync. */
    fun starting(): Notification = Notification.Builder(context, STATUS_CHANNEL)
        .setSmallIcon(R.drawable.ic_status)
        .setContentTitle("Screen Time")
        .setContentText("Screen Time is on")
        .setContentIntent(openApp)
        .setOngoing(true)
        .build()

    /**
     * "Phone · 1h 12m left", "Bedtime 8:30 pm", with the system chronometer counting down to the lock. The
     * chronometer runs on the wall clock, so the lock is moved by the gap between the trusted clock ([nowMs]) and it.
     * In parent mode: "Parent mode · ends 4:15 pm", "Time isn't counting" and **End now**. During an [sos]: "SOS is
     * on" and who has seen it, or how far it got.
     */
    fun showStatus(status: KidStatus, nowMs: Long, sos: SosView? = null) {
        val builder = Notification.Builder(context, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(if (sos != null) "SOS is on" else status.title())
            .setContentText(sos?.let { it.seenLine() ?: it.line() } ?: status.subline())
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (!status.online) builder.setSubText("Offline")
        if (status.parentMode) {
            builder.addAction(Notification.Action.Builder(null, "End now", endParentMode).build())
        }
        val lockAt = status.lockAtMs
        if (lockAt != null && sos == null) {
            builder
                .setWhen(System.currentTimeMillis() + (lockAt - nowMs))
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        } else {
            builder.setShowWhen(false)
        }
        manager.notify(STATUS_ID, builder.build())
    }

    /** A heads-up warning; it goes away by itself when the device locks. The second one buzzes on a phone. */
    fun showWarning(status: KidStatus, warning: Warning) {
        val notification = Notification.Builder(context, WARNING_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(warningTitle(status, warning))
            .setContentText(warningText(status, warning))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setTimeoutAfter(maxOf(1_000L, status.leftSec * 1000))
            .build()
        manager.notify(WARNING_ID, notification)
        if (warning == Warning.SECOND && status.deviceWord == "phone") {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
                .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 250, 150, 250), -1))
        }
    }

    /** "5 minutes of YouTube left" or "That's all your YouTube for today" (docs/SPEC.md §12.4). */
    fun showAppLimit(text: String) {
        val notification = Notification.Builder(context, WARNING_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
        manager.notify(APP_LIMIT_ID, notification)
    }

    /** "Dad said yes! +15 min 🎉" or "Dad said not this time", heads-up; it goes away by itself after a minute. */
    fun showAnswer(answer: Answer) {
        val notification = Notification.Builder(context, ANSWER_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(answerText(answer))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .build()
        manager.notify(ANSWER_ID, notification)
    }

    /**
     * "Dad added 15 min of Phone time" on the answers channel, heads-up; it goes away by itself after a minute. One
     * id for every grant: a newer grant replaces the last one, and the same grant from the socket and from FCM
     * shows once (docs/SPEC.md §10, CARD-034b).
     */
    fun showGrant(text: String) {
        val notification = Notification.Builder(context, ANSWER_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(text)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .build()
        manager.notify(GRANT_ID, notification)
    }

    fun cancelWarning() {
        manager.cancel(WARNING_ID)
    }

    /**
     * A parent's message as a heads-up: "Mum", "Night love…" (docs/SPEC.md §12.13). **Reply** in line, or **Yes** and
     * **No** for a question; a tap opens Messages. It stays until the message is read, on this device or another, or
     * answered.
     */
    fun showParentMessage(m: KidChatMessage) {
        val tag = "msg:${m.id}"
        val requestCode = tag.hashCode()
        val byName = m.byName ?: "Mum or Dad"
        val openMessages = PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(OPEN_MESSAGES, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun action(action: String) = Intent(context, MessageActionReceiver::class.java)
            .setAction(action)
            .putExtra(EXTRA_TAG, tag)
            .putExtra(EXTRA_MESSAGE_ID, m.id)
        val builder = Notification.Builder(context, ANSWER_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(byName)
            .setContentText(m.body)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openMessages)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
        if (m.question) {
            builder.addAction(
                Notification.Action.Builder(
                    null,
                    "Yes",
                    PendingIntent.getBroadcast(
                        context,
                        requestCode + 1,
                        action(MessageActionReceiver.ACTION_YES),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                ).build(),
            )
            builder.addAction(
                Notification.Action.Builder(
                    null,
                    "No",
                    PendingIntent.getBroadcast(
                        context,
                        requestCode + 2,
                        action(MessageActionReceiver.ACTION_NO),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                ).build(),
            )
        } else {
            val remote = RemoteInput.Builder(MessageActionReceiver.KEY_REPLY)
                .setLabel("Reply to $byName")
                .build()
            // Mutable, so Android can put the typed words in; the receiver is the app's own and not exported.
            val reply = PendingIntent.getBroadcast(
                context,
                requestCode + 1,
                action(MessageActionReceiver.ACTION_REPLY),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(
                Notification.Action.Builder(null, "Reply", reply)
                    .addRemoteInput(remote)
                    .build(),
            )
        }
        manager.notify(tag, requestCode, builder.build())
    }

    /**
     * In place of a parent message's notification: the kid's Reply, Yes or No from it did not go (offline, or the
     * server said no). A tap opens Messages to try again; it does not alert again. Its own `unsent:<id>` tag, so a
     * fetch that finds the message read does not take it down with the message's `msg:<id>`.
     */
    fun showNotSent(tag: String, words: String) {
        cancelMessage(tag)
        val unsent = "unsent:" + tag.removePrefix("msg:")
        val requestCode = unsent.hashCode()
        val openMessages = PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(OPEN_MESSAGES, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(context, ANSWER_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle("That didn't send")
            .setContentText(au.screentime.kid.messages.notSentText(words))
            .setStyle(Notification.BigTextStyle().bigText(au.screentime.kid.messages.notSentText(words)))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openMessages)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
        manager.notify(unsent, requestCode, builder.build())
    }

    /** Takes down the message's notification: read here, on another device, or answered. */
    fun cancelMessage(tag: String) {
        manager.cancel(tag, tag.hashCode())
    }

    /** Every notification on screen, by tag; null for the app's own, which are not a message. */
    fun messageTags(): List<String?> = manager.activeNotifications.map { it.tag }

    /**
     * "An update to Screen Time is ready" with **Update now** (docs/SPEC.md §12.1). Nobody has to tap it: it installs
     * by itself the next time the screen is off. The new version clears it when it starts.
     */
    fun showUpdate(versionName: String) {
        manager.createNotificationChannel(
            NotificationChannel(UPDATE_CHANNEL, "Updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
        val updateNow = PendingIntent.getService(
            context,
            2,
            Intent(context, KidService::class.java).setAction(KidService.ACTION_UPDATE_NOW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, UPDATE_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle("An update to Screen Time is ready")
            .setContentText("Version $versionName. It installs by itself when the screen is off.")
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .setContentIntent(updateNow)
            .addAction(Notification.Action.Builder(null, "Update now", updateNow).build())
            .build()
        manager.notify(UPDATE_ID, notification)
    }

    fun cancelUpdate() {
        manager.cancel(UPDATE_ID)
    }

    companion object {
        const val STATUS_ID = 1
        private const val WARNING_ID = 2
        private const val ANSWER_ID = 3
        private const val GRANT_ID = 4
        private const val APP_LIMIT_ID = 5
        private const val UPDATE_ID = 6
        private const val UPDATE_CHANNEL = "updates"
        private const val STATUS_CHANNEL = "status"
        private const val WARNING_CHANNEL = "warnings"
        private const val ANSWER_CHANNEL = "answers"
    }
}
