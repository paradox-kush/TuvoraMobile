package com.nuvio.app.core.telemetry.internal

/** What happens to a routine event. Decided by [TelemetrySendPolicy], applied by the service. */
internal enum class SendDecision { SEND, RECORD_ONLY, COUNT }

/**
 * Error-only sending (design §3): success-path steps stay local or become counts in `session_health`;
 * anything that signals a problem is sent now. Pure, so the cuts are testable without a network.
 * Unknown events default to SEND: a new event is never silently swallowed.
 */
internal object TelemetrySendPolicy {
    const val SCREEN_EVENT = "\$screen"
    private const val SPORTS_ALERT = "sports_alert"

    private val countedAlways = setOf("playback_started", "iptv_index_build")
    private val countedUnlessFailed = setOf("iptv_load", "epg_ingest", "epg_resolve", "epg_mapping", "torrent_start")
    // `no_peers` / `stalled`: a torrent start that ended without playing (TorrentStartWatch).
    private val failureOutcomes = setOf("failed", "error", "timeout", "unavailable", "fail", "failure", "no_peers", "stalled")

    /** Exit reasons worth a single event each; the rest (cached/background kills) become a count. */
    private const val USER_VISIBLE_IMPORTANCE_MAX = 270

    private const val SELF_EXIT_REASON = "self_exit"

    private val individualExitReasons = setOf(
        "crash", "native_crash", "anr", "initialization_failure", "user_requested_crash", "unclean_exit_suspected",
    )

    /** Alert choices and outcomes: a handful per person, never an error, never a trail. Declared before its use below. */
    private val alertSendEvents = setOf("alert_setting_changed", "alert_permission_result", "alert_aftermath", "day_two_nudge")

    /** One-time funnel events and the alert choices: sent on purpose (a handful per person), never an error, never a trail. */
    /** A device stored a ChatGPT connection (`AssistantConnectedTelemetry.EVENT`): a handful per person, always sent. */
    private const val ASSISTANT_CONNECTED = "assistant_connected"

    val explicitSendEvents: Set<String> = setOf(FirstRunFunnel.EVENT, ASSISTANT_CONNECTED) + alertSendEvents

    /** Alert planning counters: folded into `session_health` (the property `n` says how many), never sent one by one. */
    val alertCounterEvents: Set<String> = setOf(
        "alerts_planned", "alerts_skipped_opened_today", "alerts_delayed_quiet", "alerts_capped", "alert_meta_fetches",
    )

    fun decide(event: String, props: Map<String, Any>): SendDecision = when {
        event == SCREEN_EVENT -> SendDecision.RECORD_ONLY
        event in explicitSendEvents -> SendDecision.SEND
        event in alertCounterEvents -> SendDecision.COUNT
        event in countedAlways -> SendDecision.COUNT
        event in countedUnlessFailed -> if (isFailure(props)) SendDecision.SEND else SendDecision.COUNT
        // Healthy/none states are a count in session_health; a not-ready bridge is sent (once per state+reason per session).
        event == "addon_bridge_state" -> if (props["state"] in setOf("none", "ready")) SendDecision.COUNT else SendDecision.SEND
        event == "app_exit" -> decideExit(props)
        // In-app sports alerts (review round 1): a banner shown and a banner action are sent; holds and drops are counts.
        event == SPORTS_ALERT -> if (props["outcome"] in setOf("shown", "action")) SendDecision.SEND else SendDecision.COUNT
        else -> SendDecision.SEND
    }

    private val errorMarkers = listOf("fail", "freeze", "error", "crash", "timeout", "anr", "exception", "gave_up", "warning")

    /** Error events carry the recorder's last entries (`diag_trail`); routine SEND events do not. */
    fun attachesTrail(event: String, props: Map<String, Any>): Boolean =
        event !in explicitSendEvents && errorMarkers.any { it in event.lowercase() } || isFailure(props)

    fun isFailure(props: Map<String, Any>): Boolean {
        val outcome = (props["outcome"] as? String)?.lowercase()
        if (outcome != null) return outcome in failureOutcomes
        // epg_resolve has no outcome: a non-zero `unavailable` is the failure signal.
        return (props["unavailable"] as? Int ?: 0) > 0
    }

    private fun decideExit(props: Map<String, Any>): SendDecision {
        val reason = (props["reason"] as? String)?.lowercase() ?: (props["exit_reason"] as? String)?.lowercase()
        if (reason == null) return SendDecision.SEND
        // Our own deliberate kill (user Exit, restart, icon change), tagged by the Android reporter: a rate, never an event.
        if (reason == SELF_EXIT_REASON) return SendDecision.COUNT
        if (reason in individualExitReasons) return SendDecision.SEND
        // Android passes the raw ActivityManager importance (<= 270 is user-visible); other hosts pass a name.
        val raw = props["importance"]
        val foreground = when (raw) {
            is Int -> raw in 1..USER_VISIBLE_IMPORTANCE_MAX
            is String -> raw.lowercase().let { it.contains("foreground") || it.contains("perceptible") || it.contains("visible") }
            else -> false
        }
        return if (foreground) SendDecision.SEND else SendDecision.COUNT
    }
}
