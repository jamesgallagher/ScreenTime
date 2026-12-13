package au.screentime.kid.partner

/**
 * The family's own apps the kid app may update for them (docs/SPEC.md §12.1): package to the SHA-256 of the signing
 * certificate (lower-case hex). Only updates: the kid app never puts one of these on a device that does not have it.
 */
val PARTNER_APPS = mapOf(
    "io.github.jamesgallagher.wordgames" to "29765bdf3b73f969cdb33535d48e8ba7bec6d9bf62f346d5e8e41939aa1b7fee",
)

/** An app or an APK file as Android reads it: [signers] are certificate SHA-256s, lower-case hex. */
data class SignedApp(val packageName: String, val versionCode: Long, val signers: Set<String>)

/**
 * Why [caller] may not have [apk] installed, or null when it may. An app updates only itself, only when it is one of
 * [partners] and both it and the file are signed with that app's key and no other, and only to a newer version.
 */
fun refusal(caller: SignedApp?, apk: SignedApp?, partners: Map<String, String> = PARTNER_APPS): String? {
    val key = caller?.let { partners[it.packageName] } ?: return "not a known app"
    return when {
        caller.signers != setOf(key) -> "the app has another signature"
        apk == null -> "not a readable APK"
        apk.packageName != caller.packageName -> "the file is another app"
        apk.signers != setOf(key) -> "the file has another signature"
        apk.versionCode <= caller.versionCode -> "the file is not newer"
        else -> null
    }
}

/** Whether the app may be opened again after its update: never over the block screen, an SOS or a dark screen. */
fun mayReopen(screenOn: Boolean, locked: Boolean, sos: Boolean): Boolean = screenOn && !locked && !sos
