package au.screentime.parent.home

import au.screentime.core.model.api.NotificationKind
import au.screentime.core.model.api.NotificationPref
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationTextTest {
    @Test
    fun `every kind has the web's words`() {
        for (kind in NotificationKind.entries) assertTrue(notificationText(kind).title.isNotBlank(), kind.wire)
        assertEquals(NotificationText("Messages from kids", "When a kid sends you a message."), notificationText(NotificationKind.KID_MESSAGE))
        assertEquals("Replies from the other parent", notificationText(NotificationKind.PARENT_MESSAGE).title)
    }

    @Test
    fun `always-on kinds come first, then the server's order`() {
        val prefs = listOf(
            NotificationPref(NotificationKind.TAMPER, true, false),
            NotificationPref(NotificationKind.SOS, true, true),
            NotificationPref(NotificationKind.KID_MESSAGE, false, false),
            NotificationPref(NotificationKind.TIME_REQUEST, true, true),
        )
        assertEquals(
            listOf(NotificationKind.SOS, NotificationKind.TIME_REQUEST, NotificationKind.TAMPER, NotificationKind.KID_MESSAGE),
            sortedPrefs(prefs).map { it.kind },
        )
    }
}
