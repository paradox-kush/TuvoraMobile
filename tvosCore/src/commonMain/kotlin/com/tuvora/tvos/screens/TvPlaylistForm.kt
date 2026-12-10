package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.SOURCE_TYPE_M3U_FILE
import com.nuvio.app.features.iptv.SOURCE_TYPE_M3U_URL
import com.nuvio.app.features.iptv.SOURCE_TYPE_STALKER
import com.nuvio.app.features.iptv.SOURCE_TYPE_XTREAM
import com.nuvio.app.features.iptv.XtreamAccount
import com.nuvio.app.features.iptv.XtreamFormInput
import com.nuvio.app.features.iptv.parseXtreamAccount
import com.nuvio.app.features.iptv.stalker.StalkerDeviceIdMode
import com.nuvio.app.features.iptv.stalker.StalkerDeviceIdPolicy
import com.nuvio.app.features.iptv.stalker.StalkerIdentityDisclosure
import kotlin.random.Random

/**
 * What the Apple TV "Add Playlist" form holds — NuvioTV's XtreamAddDialog fields
 * (ui/screens/settings/XtreamSettingsScreen.kt). Every field is a plain value so Swift can build it;
 * blank means "not entered".
 */
data class TvPlaylistForm(
    val sourceType: String,
    /** Xtream only: true = "Paste link" (one playlist URL), false = "Enter details". */
    val pasteLink: Boolean,
    val playlistUrl: String,
    val server: String,
    val username: String,
    val password: String,
    val name: String,
    val userAgent: String,
    val m3uUrl: String,
    val portalUrl: String,
    val macAddress: String,
    val stalkerUsername: String,
    val stalkerPassword: String,
    val serialNumber: String,
    val deviceId: String,
    val sendDeviceId: Boolean,
    /** F46: optional STB identity overrides (NuvioTV XtreamAddDialog); blank = today's derived values. */
    val deviceId2: String = "",
    val signature: String = "",
    val stbModel: String = "",
    val hwVersion: String = "",
    /** F76: "auto" | "blank" | "omit" — what get_profile sends as device_id / device_id2. */
    val deviceIdMode: String = "auto",
    val epgUrl: String,
    val autoRefreshHours: Int,
    /** Step 0.3: backup server rows as typed, priority order (Xtream / M3U link / Stalker only). */
    val backupUrls: List<String>,
)

/**
 * The form's decisions, kept out of the screen so they test without UI: when Add is enabled, how the
 * fields become the shared [XtreamFormInput], and how a saved playlist pre-fills Edit.
 */
object TvPlaylistFormPolicy {
    /** NuvioTV XtreamAccount.AUTO_REFRESH_OPTIONS; 0 = off, 24 = the product default. */
    val autoRefreshOptions: List<Int> = listOf(0, 6, 12, 24, 48, 72)
    const val DEFAULT_AUTO_REFRESH_HOURS = 24

    /** NuvioTV autoRefreshLabel. */
    fun autoRefreshLabel(hours: Int): String = if (hours == 0) "Off" else "${hours}h"

    fun empty(sourceType: String = SOURCE_TYPE_XTREAM): TvPlaylistForm = TvPlaylistForm(
        sourceType = sourceType, pasteLink = false, playlistUrl = "", server = "", username = "",
        password = "", name = "", userAgent = "", m3uUrl = "", portalUrl = "", macAddress = "",
        stalkerUsername = "", stalkerPassword = "", serialNumber = "", deviceId = "", sendDeviceId = true,
        epgUrl = "", autoRefreshHours = DEFAULT_AUTO_REFRESH_HOURS, backupUrls = emptyList(),
    )

    /**
     * Whether Add/Save can be pressed. Apple TV has no document picker, so an M3U *file* playlist can
     * never be submitted here (NuvioTV shows the same "no file picker" note when none resolves). A
     * backup row with a problem blocks saving, as on the phone and NuvioTV.
     */
    fun canSubmit(form: TvPlaylistForm): Boolean = TvBackupServers.isValid(form) && when (form.sourceType) {
        SOURCE_TYPE_M3U_URL -> form.m3uUrl.isNotBlank()
        SOURCE_TYPE_M3U_FILE -> false
        SOURCE_TYPE_STALKER -> form.portalUrl.isNotBlank() && form.macAddress.isNotBlank()
        else -> if (form.pasteLink) {
            form.playlistUrl.isNotBlank()
        } else {
            form.server.isNotBlank() && form.username.isNotBlank() && form.password.isNotBlank()
        }
    }

    /**
     * The shared form input, or null when a pasted Xtream link carries no username/password (the
     * caller then lets the repository report its own "couldn't read" error). Apple TV cannot do
     * per-playlist DNS (neither can iOS), so the provider stays "system".
     */
    internal fun toInput(form: TvPlaylistForm): XtreamFormInput? {
        var server = form.server
        var username = form.username
        var password = form.password
        if (form.sourceType == SOURCE_TYPE_XTREAM && form.pasteLink) {
            val parsed = parseXtreamAccount(form.playlistUrl.trim()) ?: return null
            server = parsed.baseUrl
            username = parsed.username
            password = parsed.password
        }
        val stalker = form.sourceType == SOURCE_TYPE_STALKER
        return XtreamFormInput(
            serverUrl = (if (stalker) form.portalUrl else server).trim(),
            username = if (stalker) "" else username.trim(),
            password = if (stalker) "" else password.trim(),
            name = form.name.trim().ifEmpty { null },
            epgUrl = form.epgUrl.trim().ifEmpty { null },
            dnsProvider = "system",
            autoRefreshHours = form.autoRefreshHours,
            sourceType = form.sourceType,
            m3uUrl = form.m3uUrl.trim(),
            userAgent = form.userAgent.trim().ifEmpty { null },
            macAddress = form.macAddress.trim(),
            stalkerUsername = form.stalkerUsername.trim().ifEmpty { null },
            stalkerPassword = form.stalkerPassword.trim().ifEmpty { null },
            serialNumber = form.serialNumber.trim().ifEmpty { null },
            deviceId = form.deviceId.trim().ifEmpty { null },
            sendDeviceId = form.sendDeviceId,
            deviceId2 = if (stalker) form.deviceId2.trim().ifEmpty { null } else null,
            signature = if (stalker) form.signature.trim().ifEmpty { null } else null,
            stbModel = if (stalker) form.stbModel.trim().ifEmpty { null } else null,
            hwVersion = if (stalker) form.hwVersion.trim().ifEmpty { null } else null,
            deviceIdMode = if (stalker) StalkerDeviceIdMode.fromWire(form.deviceIdMode).wire else null,
            // Raw rows: the repository validates + normalizes them (BackupServerValidation) on save.
            backupUrls = if (TvBackupServers.supports(form.sourceType)) form.backupUrls else emptyList(),
        )
    }

    /**
     * The input for EDITING a saved playlist. An unmanaged playlist is the viewer's own: the form is read
     * exactly as [toInput] reads it (null for a pasted link with no login, so the caller falls back to the
     * URL route).
     *
     * A MANAGED playlist belongs to its provider, who keeps its server, login, backups, guide address and
     * user agent up to date. The server silently detaches a managed row when a pushed row changes any of
     * those by a single byte, and a form round trip does exactly that (trim, lower-case host, default port,
     * re-defaulted user agent). So for a managed playlist this input is built from the PULLED [pulled]
     * account (ManagedEditPolicy's rule: provider-owned fields byte-identical, never re-normalised) and the
     * form contributes only what is the viewer's: the name and the auto-refresh option. Whatever else the
     * form holds is never read. (The shared repository applies the same lock again when it saves.)
     */
    internal fun toEditInput(form: TvPlaylistForm, pulled: XtreamAccount?, managed: Boolean): XtreamFormInput? {
        if (!managed || pulled == null) return toInput(form)
        return XtreamFormInput(
            serverUrl = pulled.baseUrl,
            username = pulled.username,
            password = pulled.password,
            name = form.name.trim().ifEmpty { null },
            epgUrl = pulled.epgUrl,
            dnsProvider = pulled.dnsProvider,
            autoRefreshHours = form.autoRefreshHours,
            sourceType = pulled.sourceType,
            m3uUrl = if (pulled.sourceType == SOURCE_TYPE_M3U_URL) pulled.baseUrl else "",
            userAgent = pulled.userAgent,
            macAddress = pulled.macAddress,
            stalkerUsername = pulled.stalkerUsername,
            stalkerPassword = pulled.stalkerPassword,
            serialNumber = pulled.serialNumber,
            deviceId = pulled.deviceId,
            sendDeviceId = pulled.sendDeviceId,
            // F46: locked on managed playlists like the rest of the portal identity (owner 2026-10-03).
            deviceId2 = pulled.deviceId2,
            signature = pulled.signature,
            stbModel = pulled.stbModel,
            hwVersion = pulled.hwVersion,
            deviceIdMode = pulled.deviceIdMode,
            backupUrls = pulled.backupUrls,
        )
    }

    /** Edit pre-fill: the saved playlist's identity and options, in the fields its source type shows. */
    fun fromAccount(account: XtreamAccount): TvPlaylistForm {
        val base = empty(account.sourceType).copy(
            name = account.name,
            userAgent = account.userAgent.orEmpty(),
            epgUrl = account.epgUrl.orEmpty(),
            autoRefreshHours = account.autoRefreshHours,
            backupUrls = account.backupUrls,
        )
        return when (account.sourceType) {
            SOURCE_TYPE_M3U_URL -> base.copy(m3uUrl = account.baseUrl)
            SOURCE_TYPE_STALKER -> base.copy(
                portalUrl = account.baseUrl,
                macAddress = account.macAddress,
                stalkerUsername = account.stalkerUsername.orEmpty(),
                stalkerPassword = account.stalkerPassword.orEmpty(),
                serialNumber = account.serialNumber.orEmpty(),
                deviceId = account.deviceId.orEmpty(),
                sendDeviceId = account.sendDeviceId,
                deviceId2 = account.deviceId2.orEmpty(),
                signature = account.signature.orEmpty(),
                stbModel = account.stbModel.orEmpty(),
                hwVersion = account.hwVersion.orEmpty(),
                deviceIdMode = StalkerDeviceIdMode.fromWire(account.deviceIdMode).wire,
            )
            SOURCE_TYPE_M3U_FILE -> base
            else -> base.copy(server = account.baseUrl, username = account.username, password = account.password)
        }
    }

    // --- F76: the Device ID choice, as plain strings for SwiftUI (labels shared with the phone) ---

    /** The choices' wire values, in display order. */
    val deviceIdModes: List<String> = StalkerDeviceIdPolicy.CHOICES.map { it.first.wire }

    fun deviceIdModeLabel(wire: String): String =
        StalkerDeviceIdPolicy.CHOICES.first { it.first == StalkerDeviceIdMode.fromWire(wire) }.second

    const val DEVICE_ID_MODE_TITLE: String = StalkerDeviceIdPolicy.TITLE
    const val DEVICE_ID_MODE_HELP: String = StalkerDeviceIdPolicy.HELP

    /** Whether the Device ID / Device ID 2 text fields apply (Automatic only). */
    fun showsDeviceIdFields(wire: String): Boolean =
        StalkerDeviceIdPolicy.showsDeviceIdFields(StalkerDeviceIdMode.fromWire(wire))

    /** UX146: whether the Stalker "Advanced" identity section starts open (any saved identity value). */
    fun identityStartsOpen(form: TvPlaylistForm): Boolean = StalkerIdentityDisclosure.startsOpen(
        serial = form.serialNumber, deviceId = form.deviceId, deviceId2 = form.deviceId2,
        deviceIdMode = StalkerDeviceIdMode.fromWire(form.deviceIdMode), sendDeviceId = form.sendDeviceId,
        signature = form.signature, stbModel = form.stbModel, hwVersion = form.hwVersion,
        portalUsername = form.stalkerUsername, portalPassword = form.stalkerPassword,
    )

    /** A virtual STB MAC in Infomir's 00:1A:79 range (NuvioTV randomStbMac). */
    fun randomStbMac(): String = randomStbMac(Random.Default)

    internal fun randomStbMac(random: Random): String =
        "00:1A:79:" + (0 until 3).joinToString(":") { random.nextInt(0, 256).toString(16).uppercase().padStart(2, '0') }
}
