package com.nuvio.app.features.livetv

// RED-FIRST STUB: encodes the shipped rule (scheduledFor == currentContentId && !isCatchUp-as-captured-when-scheduled).
class LiveSourceOwnership {
    data class Ticket(val contentId: String, val replayWhenScheduled: Boolean)
    private var replay = false
    fun scheduleLiveReconnect(contentId: String): Ticket = Ticket(contentId, replay)
    fun onReplayStarted() { replay = true }
    fun onReplayEnded() { replay = false }
    fun onChannelChanged() = Unit
    fun onUserRetry() = Unit
    fun mayFire(ticket: Ticket, currentContentId: String?): Boolean =
        ticket.contentId == currentContentId && !ticket.replayWhenScheduled
}

// RED-FIRST STUB: the shipped replay had no mid-play stall deadline.
class ReplayStallPolicy {
    data class Sample(val positionMs: Long, val wantsToPlay: Boolean, val ended: Boolean)
    enum class Decision { WAIT, FAIL }
    fun sample(nowMs: Long, sample: Sample): Decision = Decision.WAIT
    fun reset() = Unit
    companion object { const val STALL_MS = 30_000L }
}
