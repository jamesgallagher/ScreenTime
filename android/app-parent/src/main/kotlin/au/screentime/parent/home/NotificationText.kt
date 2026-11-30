package au.screentime.parent.home

import au.screentime.core.model.api.NotificationKind
import au.screentime.core.model.api.NotificationPref

/** A notification kind's switch: its name and one line on when it comes (docs/SPEC.md §13, the web's words). */
data class NotificationText(val title: String, val detail: String)

/** Settings › Notifications, in the web's words (web/src/lib/settings.ts NOTIFICATION_TEXT), so the two apps match. */
fun notificationText(kind: NotificationKind): NotificationText = when (kind) {
    NotificationKind.SOS -> NotificationText("SOS", "When a kid presses SOS on their phone, and every update after.")
    NotificationKind.PARENT_MODE_REQUEST -> NotificationText("Parent mode requests", "When a kid asks a parent to unlock a device.")
    NotificationKind.TIME_REQUEST -> NotificationText("Requests for more time", "When a kid asks for more time.")
    NotificationKind.KID_MESSAGE -> NotificationText("Messages from kids", "When a kid sends you a message.")
    NotificationKind.TAMPER -> NotificationText(
        "Tampering",
        "When a device sees its clock, time zone or protection changed, or blocks a call.",
    )
    NotificationKind.PARENT_MODE_USED -> NotificationText("Parent mode started", "Each time parent mode starts on a device.")
    NotificationKind.OVERSPEND -> NotificationText("Went over while offline", "When an offline device used more time than was left.")
    NotificationKind.DEVICE_OFFLINE -> NotificationText("Device offline", "When a kid's device has not been seen for 6 hours.")
    NotificationKind.APP_APPROVAL -> NotificationText("New apps waiting for approval", "When a new app stays blocked until you answer.")
    NotificationKind.APP_INSTALLED -> NotificationText("New apps", "When an app is installed on an Android device.")
    NotificationKind.APP_FIRST_USED -> NotificationText(
        "Apps used for the first time",
        "When an app is opened for the first time on an Android device.",
    )
    NotificationKind.DEVICE_ENROLLED -> NotificationText("Device added", "When a new device is added for a kid.")
    NotificationKind.DEVICE_REMOVED -> NotificationText("Screen Time removed", "When Screen Time is taken off a device with the parent code.")
    NotificationKind.GRANT_BY_OTHER_PARENT -> NotificationText(
        "Time changed by another parent",
        "When another parent adds or takes away time, or moves bedtime.",
    )
    NotificationKind.PARENT_MESSAGE -> NotificationText("Replies from the other parent", "When another parent writes to a kid.")
}

/** Always-on kinds first, then the server's order, as the web shows them. */
fun sortedPrefs(prefs: List<NotificationPref>): List<NotificationPref> = prefs.sortedByDescending { it.essential }
