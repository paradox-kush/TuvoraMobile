package com.nuvio.app.features.recordings.internal

import co.touchlab.kermit.Logger
import com.nuvio.app.features.recordings.api.ArmKind
import com.nuvio.app.features.recordings.api.CaptureMode
import com.nuvio.app.features.recordings.api.FireResult
import com.nuvio.app.features.recordings.api.ListingInfo
import com.nuvio.app.features.recordings.api.LiveCaptureJob
import com.nuvio.app.features.recordings.api.LiveCaptureOutcome
import com.nuvio.app.features.recordings.api.KnownSizeDecision
import com.nuvio.app.features.recordings.api.LiveFootage
import com.nuvio.app.features.recordings.api.LowSpacePolicy
import com.nuvio.app.features.recordings.api.Recording
import com.nuvio.app.features.recordings.api.RecordingAlarms
import com.nuvio.app.features.recordings.api.RecordingCapabilities
import com.nuvio.app.features.recordings.api.RecordingChannel
import com.nuvio.app.features.recordings.api.RecordingFiles
import com.nuvio.app.features.recordings.api.RecordingLiveCapturer
import com.nuvio.app.features.recordings.api.RecordingProblem
import com.nuvio.app.features.recordings.api.RecordingRule
import com.nuvio.app.features.recordings.api.RuleCandidate
import com.nuvio.app.features.recordings.api.RecordingSaver
import com.nuvio.app.features.recordings.api.RecordingSchedule
import com.nuvio.app.features.recordings.api.RecordingStatus
import com.nuvio.app.features.recordings.api.RecordingFileUri
import com.nuvio.app.features.recordings.api.RecordingsPort
import com.nuvio.app.features.recordings.api.RecordingsState
import com.nuvio.app.features.recordings.api.SaveOutcome
import com.nuvio.app.features.recordings.api.SaveRequest
import com.nuvio.app.features.recordings.api.ScheduleResult
import com.nuvio.app.features.recordings.api.SeriesRule
import io.ktor.util.date.GMTDate
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Orchestrates recordings: what is scheduled, what is running, what is saved. One instance per
 * process, created by the platform composition root. All state (the document, the fire ledger, the
 * running jobs) is owned by [mutex]; nothing awaits a save while holding it.
 *
 * Durations use the monotonic [timeSource], never the wall clock (a timezone or NTP jump must not
 * change how long a save "took"). Cancellation is never swallowed: a cancelled caller sees it
 * rethrown after the claim is released as FAILED(STALLED) (system teardown, retryable); only the
 * explicit [cancel] records CANCELLED_BY_USER.
 *
 * LIVE capture runs through [liveCapturer] (null where the platform cannot: a due LIVE schedule then fails as
 * [RecordingProblem.LIVE_CAPTURE_PENDING]). A live recording owns a DIRECTORY ([RecordingLiveLayout]); the
 * capturer fills it, only the user's Delete / Retry / Cancel-before-footage ever removes it, and a retry inside
 * the slot continues into the same directory. Footage is never thrown away by a failure: giving up, a full disk
 * or the user pressing Stop with something recorded all end as a DONE recording (cut short where it was).
 */
class RecordingsRepository(
    private val files: RecordingFiles,
    private val alarms: RecordingAlarms,
    private val saver: RecordingSaver,
    override val capabilities: RecordingCapabilities,
    private val lowSpacePolicy: () -> LowSpacePolicy = { LowSpacePolicy.STOP },
    private val preMs: Long = RecordingSchedulePolicy.DEFAULT_PRE_MS,
    private val postMs: Long = RecordingSchedulePolicy.DEFAULT_POST_MS,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    /** Wall clock for paths that have no caller-supplied time (cancel, delete after a cold start). */
    private val clock: () -> Long = { GMTDate().timestamp },
    /** Records live programmes. Null where the platform cannot (a due LIVE schedule then fails as LIVE_CAPTURE_PENDING). */
    private val liveCapturer: RecordingLiveCapturer? = null,
) : RecordingsPort {

    private val log = Logger.withTag("Recordings")
    private val mutex = Mutex()
    private val origin = timeSource.markNow()

    // Everything below is guarded by [mutex].
    private var loaded = false
    private var doc = RecordingsDocument()
    private var ledger = RecordingFireLedger()
    private val running = HashMap<String, Job>()

    /** Stops by the operating system in flight, by schedule id: the run's cancellation ends with this problem ([stopForSystem]). */
    private val systemStops = HashMap<String, SystemStop>()

    private class SystemStop(val problem: RecordingProblem) {
        val done = CompletableDeferred<FireResult>()
    }

    private val _state = MutableStateFlow(RecordingsState())
    override val state: StateFlow<RecordingsState> = _state.asStateFlow()
    private val _progress = MutableStateFlow<Map<String, Long>>(emptyMap())
    override val progress: StateFlow<Map<String, Long>> = _progress.asStateFlow()

    private val ledgerJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun playableUri(recording: Recording): String? {
        if (recording.status != RecordingStatus.DONE) return null
        val path = files.pathFor(recording.fileName)
        return if (files.sizeOf(path) > 0L) RecordingFileUri.fromPath(path) else null
    }

    private fun elapsedMs(): Long = origin.elapsedNow().inWholeMilliseconds

    // ---- loading, persistence -------------------------------------------------------------

    private suspend fun <T> locked(nowMs: Long, block: suspend () -> T): T = mutex.withLock {
        if (!loaded) loadLocked(nowMs)
        block()
    }

    override suspend fun start(nowMs: Long) {
        locked(nowMs) { rearmAllLocked(nowMs); publish() }
    }

    private suspend fun loadLocked(nowMs: Long) {
        val text = files.read(STATE_FILE)
        doc = RecordingsCodec.decode(text) ?: run {
            // Not a JSON object: never overwrite it, move it out of the way and start clean.
            log.w { "recordings state unreadable, kept aside" }
            files.keepAside(STATE_FILE)
            RecordingsDocument()
        }
        // v1 kept the ledger in a second file: fold it in once, then retire the file (below, after the
        // v2 document is on disk, so a crash in between leaves the old file to be read again).
        val migrating = doc.loadedVersion < 2
        ledger = RecordingFireLedger(if (migrating) readLegacyLedger() else doc.ledgerState)
        loaded = true
        // A RUNNING claim now belongs to a process that is gone.
        for (id in ledger.recoverAfterRestart()) {
            val schedule = doc.scheduleValues.firstOrNull { it.id == id }
            val row = doc.recordingValues.firstOrNull { it.id == recordingIdFor(id) }
            if (schedule != null && schedule.mode == CaptureMode.LIVE) {
                // The pieces the dead process recorded stay: retry into the same directory, or keep them if the slot is spent.
                val dir = files.pathFor(RecordingLiveLayout.dirNameFor(schedule.id))
                afterLiveFailureLocked(schedule, RecordingProblem.STALLED, offline = false, nowMs = nowMs, token = null) { settleLive(dir) }
            } else if (schedule != null) {
                // Whatever the dead process wrote to the .part file is kept: the saver resumes it if the server allows.
                val partial = row?.let { files.sizeOf(partPath(files.pathFor(it.fileName))) } ?: 0L
                afterFailureLocked(schedule, RecordingProblem.STALLED, offline = false, nowMs = nowMs, written = partial, rangeSupported = true)
            } else if (row != null && row.status == RecordingStatus.RECORDING) {
                edit(recordings = { list -> list.map { if (it.id == row.id) it.copy(status = RecordingStatus.FAILED, problem = RecordingProblem.STALLED) else it } })
            }
        }
        reconcileRecordingRowsLocked(nowMs)
        failImplausiblyTinySavesLocked()
        if (persistState() && migrating) files.keepAside(LEDGER_FILE)
    }

    /**
     * A catch-up save marked DONE that is only a few KiB for a programme of a minute or more is not a
     * recording (older builds saved a provider's HLS playlist text as the file). The row says so; the
     * file is left alone and nothing is retried.
     */
    private fun failImplausiblyTinySavesLocked() {
        val bad = doc.recordingValues.filter {
            it.status == RecordingStatus.DONE && it.mode == CaptureMode.CATCH_UP &&
                RecordingSanityGuard.implausiblyTiny(it.programmeEndMs - it.programmeStartMs, it.sizeBytes)
        }.map { it.id }.toSet()
        if (bad.isEmpty()) return
        edit(recordings = { list ->
            list.map {
                if (it.id in bad) it.copy(status = RecordingStatus.FAILED, problem = RecordingProblem.UNSUPPORTED_FORMAT, retrySource = null, problemNeedBytes = null, problemFreeBytes = null) else it
            }
        })
    }

    /**
     * A row still RECORDING after the RUNNING claims were recovered has a ledger entry that is not
     * RUNNING, so nothing is writing to it. DONE in the ledger means the save finished: finish the row
     * from the file. Anything else is a lost run: the retry policy decides, or the row is failed.
     */
    private suspend fun reconcileRecordingRowsLocked(nowMs: Long) {
        for (row in doc.recordingValues.filter { it.status == RecordingStatus.RECORDING }) {
            val sid = row.scheduleId
            val schedule = sid?.let { id -> doc.scheduleValues.firstOrNull { it.id == id } }
            val target = files.pathFor(row.fileName)
            if (sid != null && ledger.stateOf(sid) == FireState.DONE && files.sizeOf(target) > 0L) {
                edit(
                    schedules = { list -> list.filterNot { it.id == sid } },
                    recordings = { list ->
                        val size = RecordingLiveLayout.dirOf(row.fileName)?.let { files.treeSizeOf(files.pathFor(it)) } ?: files.sizeOf(target)
                        list.map { if (it.id == row.id) it.copy(status = RecordingStatus.DONE, endedAtMs = row.endedAtMs ?: nowMs, sizeBytes = size, problem = null, retrySource = null) else it }
                    },
                )
                alarms.disarm(sid)
            } else if (schedule != null && schedule.mode == CaptureMode.LIVE) {
                val dir = files.pathFor(RecordingLiveLayout.dirNameFor(schedule.id))
                afterLiveFailureLocked(schedule, RecordingProblem.STALLED, offline = false, nowMs = nowMs, token = null) { settleLive(dir) }
            } else if (schedule != null) {
                val partial = files.sizeOf(partPath(target))
                afterFailureLocked(schedule, RecordingProblem.STALLED, offline = false, nowMs = nowMs, written = partial, rangeSupported = true)
            } else {
                edit(recordings = { list -> list.map { if (it.id == row.id) it.copy(status = RecordingStatus.FAILED, problem = RecordingProblem.STALLED, endedAtMs = row.endedAtMs ?: nowMs) else it } })
            }
        }
    }

    private suspend fun readLegacyLedger(): FireLedgerState {
        val text = files.read(LEDGER_FILE) ?: return FireLedgerState()
        return try {
            ledgerJson.decodeFromString(FireLedgerState.serializer(), text)
        } catch (e: IllegalArgumentException) {
            // Losing the ledger can only repeat a save, never lose one: keep it aside and carry on.
            log.w { "fire ledger unreadable, kept aside" }
            files.keepAside(LEDGER_FILE)
            FireLedgerState()
        }
    }

    /** One atomic write: the ledger rides in the same document, so the two can never disagree on disk. */
    private suspend fun persistState(): Boolean {
        doc = doc.withLedger(ledger.snapshot())
        return try {
            files.write(STATE_FILE, RecordingsCodec.encode(doc))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.e(e) { "could not write recordings state" }
            false
        }
    }

    private fun publish() {
        _state.value = RecordingsState(
            schedules = doc.scheduleValues,
            series = doc.seriesValues,
            rules = doc.ruleValues,
            recordings = doc.recordingValues,
            exactAllowed = alarms.exactAllowed(),
            loaded = loaded,
        )
    }

    private fun edit(
        schedules: (List<RecordingSchedule>) -> List<RecordingSchedule> = { it },
        series: (List<SeriesRule>) -> List<SeriesRule> = { it },
        recordings: (List<Recording>) -> List<Recording> = { it },
        rules: (List<RecordingRule>) -> List<RecordingRule> = { it },
    ) {
        doc = doc.copy(
            schedules = doc.schedules.reconcile(schedules(doc.scheduleValues)) { it.id },
            series = doc.series.reconcile(series(doc.seriesValues)) { it.id },
            recordings = doc.recordings.reconcile(recordings(doc.recordingValues)) { it.id },
            rules = doc.rules.reconcile(rules(doc.ruleValues)) { it.id },
        )
    }

    private suspend fun commit() {
        persistState()
        publish()
    }

    private fun recordingIdFor(scheduleId: String) = "rec:$scheduleId"

    private fun removeRecordingRow(id: String) = edit(recordings = { list -> list.filterNot { it.id == id } })

    private fun partPath(path: String) = "$path.part"

    /** The partial and the sidecar naming the link it came from: they live and die together. */
    private suspend fun deletePartial(target: String) {
        files.delete(partPath(target))
        files.delete(partPath(target) + ".meta")
    }

    /**
     * A schedule that is leaving (cancelled, its series stopped) may hold a partial from an earlier
     * attempt, with no row left to name it. The name is [fileNameFor] of the link the save used, so it is
     * derived from the links this schedule would have saved from, plus every extension [fileNameFor]
     * can produce (the window the links were built for has moved on).
     */
    private suspend fun deletePartialsOf(schedule: RecordingSchedule) {
        if (schedule.mode == CaptureMode.LIVE) {
            deleteLiveDir(RecordingLiveLayout.dirNameFor(schedule.id), recordingIdFor(schedule.id))
            return
        }
        val links = CatchUpSaveLinks.candidates(schedule.channel, schedule.programmeStartMs, schedule.programmeEndMs, clock())
        val names = (links.map { fileNameFor(schedule, it) } + SAVE_EXTENSIONS.map { fileNameFor(schedule, "link.$it") }).distinct()
        for (name in names) deletePartial(files.pathFor(name))
    }

    /**
     * A LIVE schedule that is leaving (cancelled, its series stopped) may own footage an earlier attempt recorded
     * before the stream dropped; the row was removed while the retry waited, so nothing names it. That footage is a
     * recording the user already has: it is finished as DONE (the same as pressing Stop) instead of deleted.
     * True = kept (the schedule is gone and the row exists); false = nothing recorded, the caller deletes the dir.
     */
    private suspend fun keepLiveFootageOf(schedule: RecordingSchedule): Boolean {
        if (schedule.mode != CaptureMode.LIVE) return false
        val footage = settleLive(files.pathFor(RecordingLiveLayout.dirNameFor(schedule.id))) ?: return false
        finishLiveRow(schedule, null, footage, null, clock())
        return true
    }

    /** A live recording's whole directory goes, and the capturer forgets its link budget. */
    private suspend fun deleteLiveDir(dirName: String, recordingId: String) {
        files.deleteTree(files.pathFor(dirName))
        liveCapturer?.forget(recordingId)
    }

    // ---- alarms ---------------------------------------------------------------------------

    private fun armAt(s: RecordingSchedule, nowMs: Long): ArmKind {
        val at = RecordingSchedulePolicy.fireTimeMs(s)
        // A time that has passed gets an alarm a few seconds out, never "in the past".
        return alarms.arm(s.id, if (at <= nowMs) nowMs + OVERDUE_REARM_DELAY_MS else at)
    }

    private fun rearmAllLocked(nowMs: Long) {
        for (s in doc.scheduleValues) {
            if (ledger.stateOf(s.id) == FireState.RUNNING) continue
            armAt(s, nowMs)
        }
    }

    override suspend fun rearmAll(nowMs: Long) {
        locked(nowMs) { rearmAllLocked(nowMs); publish() }
    }

    // ---- scheduling -----------------------------------------------------------------------

    override suspend fun scheduleProgramme(
        channel: RecordingChannel,
        title: String,
        episode: String?,
        description: String?,
        startMs: Long,
        endMs: Long,
        nowMs: Long,
    ): ScheduleResult = locked(nowMs) {
        val mode = RecordingSchedulePolicy.modeFor(channel, startMs, endMs, nowMs, capabilities)
            ?: return@locked ScheduleResult.CannotRecord
        val candidate = RecordingSchedule(
            id = "${channel.key}:$startMs", channel = channel, title = title, episode = episode, description = description,
            programmeStartMs = startMs, programmeEndMs = endMs, mode = mode, preMs = preMs, postMs = postMs,
        )
        val existing = doc.scheduleValues
        existing.firstOrNull { it.channel.key == channel.key && it.programmeStartMs == startMs }
            ?.let { return@locked ScheduleResult.Duplicate(it) }
        val clashes = RecordingSchedulePolicy.clashes(candidate, existing)
        edit(schedules = { it + candidate })
        val arm = armAt(candidate, nowMs)
        commit()
        // Only a notice: the estimate (padded) plus the floor against what is free now. Never blocks.
        val tight = RecordingSpacePolicy.spaceTight(files.freeBytes(), endMs - startMs + preMs + postMs)
        ScheduleResult.Scheduled(candidate, arm, clashes, spaceTight = tight, startsNow = RecordingSchedulePolicy.startsNow(candidate, nowMs))
    }

    override suspend fun addSeriesRule(
        channel: RecordingChannel,
        title: String,
        keepLast: Int,
        listings: List<ListingInfo>,
        nowMs: Long,
        onlyNew: Boolean,
    ): List<RecordingSchedule> = locked(nowMs) {
        val id = SeriesRuleIds.of(channel.key, title)
        // Recording the series again keeps the airings the viewer skipped.
        val kept = doc.seriesValues.firstOrNull { it.id == id }?.skipped.orEmpty()
        val rule = SeriesRule(id = id, channel = channel, title = title, keepLast = keepLast, onlyNew = onlyNew, skipped = kept)
        edit(series = { list -> list.filterNot { it.id == id } + rule })
        val created = expandLocked(rule, listings, nowMs)
        commit()
        created
    }

    override suspend fun expandSeries(ruleId: String, listings: List<ListingInfo>, nowMs: Long): List<RecordingSchedule> =
        locked(nowMs) {
            val rule = doc.seriesValues.firstOrNull { it.id == ruleId } ?: return@locked emptyList()
            val created = expandLocked(rule, listings, nowMs)
            if (created.isNotEmpty()) commit()
            created
        }

    private fun expandLocked(rule: SeriesRule, listings: List<ListingInfo>, nowMs: Long): List<RecordingSchedule> {
        val created = SeriesExpansion.expand(
            rule = rule, listings = RecordingRulePolicy.seriesListings(rule, listings), existingSchedules = doc.scheduleValues, existingRecordings = doc.recordingValues,
            nowMs = nowMs, preMs = preMs, postMs = postMs,
            modeFor = { s, e -> RecordingSchedulePolicy.modeFor(rule.channel, s, e, nowMs, capabilities) },
        )
        if (created.isEmpty()) return created
        edit(schedules = { it + created })
        created.forEach { armAt(it, nowMs) }
        return created
    }

    override suspend fun removeSeriesRule(ruleId: String, cancelUpcoming: Boolean) {
        locked(clock()) {
            val waiting = if (cancelUpcoming) {
                // A schedule with a live capture is in `running`: it finishes and keeps its row.
                doc.scheduleValues.filter { it.seriesRuleId == ruleId && it.id !in running }.map { it.id }
            } else {
                emptyList()
            }
            val hadRule = doc.seriesValues.any { it.id == ruleId } || doc.ruleValues.any { it.id == ruleId }
            if (!hadRule && waiting.isEmpty()) return@locked
            waiting.forEach { id ->
                alarms.disarm(id); ledger.forget(id)
                doc.scheduleValues.firstOrNull { it.id == id }?.let { if (!keepLiveFootageOf(it)) deletePartialsOf(it) }
            }
            edit(
                schedules = { list -> list.filterNot { it.id in waiting } },
                series = { list -> list.filterNot { it.id == ruleId } },
                rules = { list -> list.filterNot { it.id == ruleId } },
            )
            commit()
        }
    }

    // ---- repeating and keyword rules --------------------------------------------------------

    override suspend fun saveRule(rule: RecordingRule) {
        locked(clock()) {
            val kept = doc.ruleValues.firstOrNull { it.id == rule.id }?.skipped.orEmpty()
            val merged = if (kept.isEmpty()) rule else RecordingRulePolicy.withSkips(rule, (kept + rule.skipped).distinct())
            edit(rules = { list -> list.filterNot { it.id == rule.id } + merged })
            commit()
        }
    }

    override suspend fun applyRule(ruleId: String, candidates: List<RuleCandidate>, nowMs: Long): List<RecordingSchedule> =
        locked(nowMs) {
            val rule = doc.ruleValues.firstOrNull { it.id == ruleId } ?: return@locked emptyList()
            val created = RecordingRulePolicy.plan(
                rule = rule, candidates = candidates, existingSchedules = doc.scheduleValues,
                existingRecordings = doc.recordingValues, nowMs = nowMs, preMs = preMs, postMs = postMs,
                modeFor = { ch, s, e -> RecordingSchedulePolicy.modeFor(ch, s, e, nowMs, capabilities) },
            )
            if (created.isEmpty()) return@locked created
            edit(schedules = { it + created })
            created.forEach { armAt(it, nowMs) }
            commit()
            created
        }

    override suspend fun skip(scheduleId: String) {
        val now = clock()
        locked(now) {
            if (scheduleId in running) return@locked // a running capture is stopped by cancel below
            val s = doc.scheduleValues.firstOrNull { it.id == scheduleId } ?: return@locked
            val ruleId = s.seriesRuleId ?: return@locked
            val occurrence = RecordingRuleIds.occurrence(s.channel.key, s.programmeStartMs)
            edit(
                series = { list ->
                    list.map { if (it.id == ruleId) it.copy(skipped = RecordingRulePolicy.withSkip(it.skipped, occurrence, now)) else it }
                },
                rules = { list -> list.map { if (it.id == ruleId) RecordingRulePolicy.skip(it, occurrence, now) else it } },
            )
            // Persisted by cancel's commit below; a crash in between at worst brings the airing back once.
        }
        cancel(scheduleId)
    }

    // ---- cancel, delete, retry ------------------------------------------------------------

    override suspend fun cancel(scheduleId: String) {
        val job = mutex.withLock {
            running[scheduleId]?.let { return@withLock it }
            if (!loaded) loadLocked(clock())
            alarms.disarm(scheduleId)
            val leaving = doc.scheduleValues.firstOrNull { it.id == scheduleId }
            if (leaving != null) {
                if (!keepLiveFootageOf(leaving)) deletePartialsOf(leaving)
                edit(schedules = { list -> list.filterNot { it.id == scheduleId } })
                ledger.forget(scheduleId)
                commit()
            }
            null
        }
        // A running capture finishes itself: the fire coroutine records CANCELLED_BY_USER.
        job?.cancel(CancellationException("cancelled by user"))
    }

    override suspend fun deleteRecording(id: String) {
        val scheduleId = id.removePrefix("rec:")
        val job = mutex.withLock { running[scheduleId] }
        job?.cancel(CancellationException("cancelled by user"))
        if (job != null) {
            // The fire coroutine stops the capture and publishes its footage: the directory must not be deleted
            // from under it. Bounded, so a capturer that never winds down cannot hold Delete for ever.
            var waited = 0L
            while (waited < DELETE_WAIT_MS && mutex.withLock { running.containsKey(scheduleId) }) {
                delay(DELETE_POLL_MS)
                waited += DELETE_POLL_MS
            }
        }
        locked(clock()) {
            val row = doc.recordingValues.firstOrNull { it.id == id } ?: return@locked
            deleteFilesOf(row)
            removeRecordingRow(id)
            row.scheduleId?.let { ledger.forget(it) }
            commit()
        }
    }

    private suspend fun deleteFilesOf(row: Recording) {
        RecordingLiveLayout.dirOf(row.fileName)?.let { dir ->
            deleteLiveDir(dir, row.id)
            return
        }
        val path = files.pathFor(row.fileName)
        files.delete(path)
        if (row.status != RecordingStatus.DONE) deletePartial(path)
    }

    override suspend fun retry(recordingId: String, nowMs: Long) {
        locked(nowMs) {
            val row = doc.recordingValues.firstOrNull { it.id == recordingId } ?: return@locked
            val source = row.retrySource ?: return@locked
            if (row.status != RecordingStatus.FAILED && row.status != RecordingStatus.CANCELLED) return@locked
            if (doc.scheduleValues.any { it.id == source.id }) return@locked
            RecordingLiveLayout.dirOf(row.fileName)?.let { deleteLiveDir(it, recordingId) }
            deletePartial(files.pathFor(row.fileName))
            removeRecordingRow(recordingId)
            ledger.forget(source.id)
            val again = source.copy(attempts = 0, nextTryMs = nowMs)
            edit(schedules = { it + again })
            armAt(again, nowMs)
            commit()
        }
    }

    // ---- overdue sweep --------------------------------------------------------------------

    override suspend fun overdueIds(nowMs: Long): List<String> = locked(nowMs) {
        doc.scheduleValues.filter {
            RecordingSchedulePolicy.fireTimeMs(it) <= nowMs &&
                ledger.stateOf(it.id).let { s -> s != FireState.RUNNING && s != FireState.DONE }
        }.map { it.id }
    }

    override suspend fun sweepOverdue(nowMs: Long) {
        val ids = overdueIds(nowMs)
        coroutineScope { ids.map { id -> async { fire(id, nowMs) } }.awaitAll() }
    }

    // ---- fire -----------------------------------------------------------------------------

    private class Run(
        val schedule: RecordingSchedule,
        val token: String,
        val request: SaveRequest,
        val targetPath: String,
        val fromMs: Long,
        val toMs: Long,
        val cancelJob: CompletableJob,
        val recordingId: String,
    )

    private sealed interface Begin {
        data class Finished(val result: FireResult) : Begin
        data class Go(val run: Run) : Begin
        data class GoLive(val run: LiveRun) : Begin
    }

    private class LiveRun(
        val schedule: RecordingSchedule,
        val token: String,
        val job: LiveCaptureJob,
        val cancelJob: CompletableJob,
        val recordingId: String,
    )

    override suspend fun fire(scheduleId: String, nowMs: Long): FireResult {
        val begin = locked(nowMs) { beginLocked(scheduleId, nowMs) }
        return when (begin) {
            is Begin.Finished -> begin.result
            is Begin.GoLive -> settlingSystemStop(scheduleId) { runLive(begin.run, nowMs) }
            is Begin.Go -> settlingSystemStop(scheduleId) { runSave(begin.run, nowMs) }
        }
    }

    /**
     * Runs a capture and, however it ends, answers a [stopForSystem] that is waiting on it (a capture that finished on
     * its own just before the stop landed answers with its own result), so the caller never waits forever.
     */
    private suspend fun settlingSystemStop(scheduleId: String, run: suspend () -> FireResult): FireResult {
        var result: FireResult? = null
        try {
            return run().also { result = it }
        } finally {
            withContext(NonCancellable) {
                val stop = mutex.withLock { systemStops.remove(scheduleId) }
                if (stop != null) stop.done.complete(result ?: FireResult.Failed(stop.problem))
            }
        }
    }

    override suspend fun stopForSystem(scheduleId: String, problem: RecordingProblem): FireResult {
        val now = clock()
        var notStarted: FireResult? = null
        val inFlight: Pair<Job, SystemStop>? = mutex.withLock {
            if (!loaded) loadLocked(now)
            val job = running[scheduleId]
            if (job == null) {
                notStarted = failNotStartedLocked(scheduleId, problem, now)
                null
            } else {
                job to systemStops.getOrPut(scheduleId) { SystemStop(problem) }
            }
        }
        if (inFlight == null) return notStarted ?: FireResult.NotFound
        val (job, stop) = inFlight
        // The run's cancellation handler sees the entry in [systemStops] and ends it with [problem], not as a user cancel.
        job.cancel(CancellationException("stopped by the system: $problem"))
        return stop.done.await()
    }

    /** The capture never began: a FAILED row with Retry. Anything an earlier attempt left on disk stays for that retry. */
    private suspend fun failNotStartedLocked(scheduleId: String, problem: RecordingProblem, nowMs: Long): FireResult {
        val schedule = doc.scheduleValues.firstOrNull { it.id == scheduleId } ?: return FireResult.NotFound
        val token = when (val claim = ledger.claim(scheduleId, elapsedMs())) {
            is RecordingFireLedger.Claim.Claimed -> claim.token
            RecordingFireLedger.Claim.AlreadyRunning, RecordingFireLedger.Claim.AlreadyDone -> return FireResult.AlreadyHandled
        }
        ledger.release(token, FireOutcome.FAILED, problem)
        terminalRow(schedule, problem, nowMs, target = null)
        commit()
        return FireResult.Failed(problem)
    }

    private suspend fun beginLocked(scheduleId: String, nowMs: Long): Begin {
        val schedule = doc.scheduleValues.firstOrNull { it.id == scheduleId } ?: return Begin.Finished(FireResult.NotFound)
        val token = when (val claim = ledger.claim(scheduleId, elapsedMs())) {
            is RecordingFireLedger.Claim.Claimed -> claim.token
            RecordingFireLedger.Claim.AlreadyRunning, RecordingFireLedger.Claim.AlreadyDone ->
                return Begin.Finished(FireResult.AlreadyHandled)
        }
        when (val decision = RecordingSchedulePolicy.onFire(schedule, nowMs)) {
            is FireDecision.Rearm -> {
                ledger.release(token, FireOutcome.FAILED, RecordingProblem.UNKNOWN)
                alarms.arm(schedule.id, decision.atMs)
                commit()
                return Begin.Finished(FireResult.Rearmed(decision.atMs))
            }
            FireDecision.Missed ->
                // The slot is over. Footage an earlier attempt left is still a recording; only nothing at all is "missed".
                return Begin.Finished(
                    if (schedule.mode == CaptureMode.LIVE) {
                        val kept = settleLive(RecordingLiveLayout.dirNameFor(schedule.id).let { files.pathFor(it) })
                        if (kept != null) finishLiveRow(schedule, token, kept, RecordingProblem.STALLED, nowMs)
                        else failTerminal(schedule, token, RecordingProblem.MISSED, nowMs)
                    } else {
                        failTerminal(schedule, token, RecordingProblem.MISSED, nowMs)
                    },
                )
            FireDecision.Expired -> return Begin.Finished(failTerminal(schedule, token, RecordingProblem.MISSED, nowMs))
            is FireDecision.StartLive -> return beginLive(schedule, token, decision.stopAtMs, nowMs)
            is FireDecision.StartCatchUpSave -> return beginCatchUp(schedule, token, decision, nowMs)
        }
    }

    private suspend fun beginCatchUp(schedule: RecordingSchedule, token: String, d: FireDecision.StartCatchUpSave, nowMs: Long): Begin {
        val candidates = CatchUpSaveLinks.candidates(schedule.channel, d.fromMs, d.toMs, nowMs)
        CatchUpSaveLinks.problemFor(candidates)?.let { return Begin.Finished(failTerminal(schedule, token, it, nowMs)) }

        val fileName = fileNameFor(schedule, candidates.first())
        val target = files.pathFor(fileName)
        val resumeFrom = files.sizeOf(partPath(target))
        val estimate = RecordingSpacePolicy.estimateBytes(d.toMs - d.fromMs)

        // Only the floor refuses a start; the estimate never does (the real size is checked once it is declared).
        when (val space = RecordingSpacePolicy.preStart(files.freeBytes(), lowSpacePolicy(), doc.recordingValues)) {
            SpaceDecision.Proceed -> Unit
            is SpaceDecision.DeleteThenProceed -> deleteRecordings(space.ids)
            is SpaceDecision.Refuse -> return Begin.Finished(failTerminal(schedule, token, space.problem, nowMs))
        }

        val recordingId = recordingIdFor(schedule.id)
        val row = Recording(
            id = recordingId, scheduleId = schedule.id, channelKey = schedule.channel.key, channelName = schedule.channel.name,
            title = schedule.title, episode = schedule.episode, description = schedule.description,
            programmeStartMs = schedule.programmeStartMs, programmeEndMs = schedule.programmeEndMs,
            startedAtMs = nowMs, endedAtMs = null, status = RecordingStatus.RECORDING, mode = CaptureMode.CATCH_UP,
            sizeBytes = resumeFrom, fileName = fileName, seriesRuleId = schedule.seriesRuleId,
        )
        edit(recordings = { list -> list.filterNot { it.id == recordingId } + row })
        alarms.disarm(schedule.id)

        val parent = currentCoroutineContext()[Job]
        val cancelJob = Job(parent)
        running[schedule.id] = cancelJob
        commit() // the RUNNING claim reaches disk before the first byte
        val request = SaveRequest(
            candidates = candidates, headers = schedule.channel.headers, targetPath = target,
            resumeFromBytes = resumeFrom, estimatedBytes = estimate,
            spaceCheck = { expected -> checkSpaceDuringCapture(expected) },
            onKnownTotal = { total, onDisk -> checkKnownSize(total, onDisk) },
            programmeMs = schedule.programmeEndMs - schedule.programmeStartMs,
            channelKey = schedule.channel.key,
        )
        return Begin.Go(Run(schedule, token, request, target, d.fromMs, d.toMs, cancelJob, recordingId))
    }


    // ---- live ---------------------------------------------------------------------------------

    private suspend fun beginLive(schedule: RecordingSchedule, token: String, stopAtMs: Long, nowMs: Long): Begin {
        val capturer = liveCapturer ?: return Begin.Finished(failTerminal(schedule, token, RecordingProblem.LIVE_CAPTURE_PENDING, nowMs))
        val dirName = RecordingLiveLayout.dirNameFor(schedule.id)
        val dir = files.pathFor(dirName)
        // Live size is always an estimate: it never refuses on its own. Only the floor does; mid-capture the footage is kept.
        when (val space = RecordingSpacePolicy.preStart(files.freeBytes(), lowSpacePolicy(), doc.recordingValues)) {
            SpaceDecision.Proceed -> Unit
            is SpaceDecision.DeleteThenProceed -> deleteRecordings(space.ids)
            is SpaceDecision.Refuse ->
                return Begin.Finished(afterLiveFailureLocked(schedule, space.problem, false, nowMs, token) { settleLive(dir) })
        }

        val recordingId = recordingIdFor(schedule.id)
        val row = liveRowFor(schedule, nowMs).copy(startedAtMs = nowMs, endedAtMs = null, status = RecordingStatus.RECORDING, sizeBytes = files.treeSizeOf(dir))
        edit(recordings = { list -> list.filterNot { it.id == recordingId } + row })
        alarms.disarm(schedule.id)

        val cancelJob = Job(currentCoroutineContext()[Job])
        running[schedule.id] = cancelJob
        commit() // the RUNNING claim reaches disk before the first byte
        val job = LiveCaptureJob(recordingId = recordingId, dir = dir, stopAtMs = stopAtMs, channel = schedule.channel)
        return Begin.GoLive(LiveRun(schedule, token, job, cancelJob, recordingId))
    }

    private fun liveRowFor(schedule: RecordingSchedule, nowMs: Long): Recording {
        val id = recordingIdFor(schedule.id)
        return doc.recordingValues.firstOrNull { it.id == id } ?: Recording(
            id = id, scheduleId = schedule.id, channelKey = schedule.channel.key, channelName = schedule.channel.name,
            title = schedule.title, episode = schedule.episode, description = schedule.description,
            programmeStartMs = schedule.programmeStartMs, programmeEndMs = schedule.programmeEndMs,
            startedAtMs = nowMs, endedAtMs = nowMs, status = RecordingStatus.RECORDING, mode = CaptureMode.LIVE,
            fileName = RecordingLiveLayout.fileNameFor(schedule.id), seriesRuleId = schedule.seriesRuleId,
        )
    }

    /** What the directory holds, published as one playable playlist; null when nothing was recorded. */
    private suspend fun settleLive(dir: String): LiveFootage? =
        liveCapturer?.settle(dir)?.takeIf { it.bytes > 0L }

    private suspend fun runLive(run: LiveRun, nowMs: Long): FireResult {
        val capturer = liveCapturer ?: return withContext(NonCancellable) {
            mutex.withLock { running.remove(run.schedule.id); failTerminal(run.schedule, run.token, RecordingProblem.LIVE_CAPTURE_PENDING, nowMs) }
        }
        val mark = timeSource.markNow()
        var lastReported = -1L
        val progress: (Long, Long) -> Unit = { bytes, _ ->
            if (lastReported < 0 || bytes - lastReported >= PROGRESS_STEP_BYTES || bytes < lastReported) {
                lastReported = bytes
                _progress.update { it + (run.recordingId to bytes) }
            }
        }
        var kept: suspend () -> LiveFootage? = { null }
        val outcome: LiveCaptureOutcome = try {
            withContext(run.cancelJob) { capturer.capture(run.job, progress) }
        } catch (e: CancellationException) {
            val now = nowMs + mark.elapsedNow().inWholeMilliseconds
            val stop = withContext(NonCancellable) { mutex.withLock { systemStops[run.schedule.id] } }
            if (stop != null) {
                // The operating system ended it ([stopForSystem]): what was recorded is kept as a shorter recording.
                val result = withContext(NonCancellable) {
                    mutex.withLock {
                        running.remove(run.schedule.id)
                        afterLiveFailureLocked(run.schedule, stop.problem, offline = false, nowMs = now, token = run.token) {
                            settleLive(run.job.dir)
                        }
                    }
                }
                stop.done.complete(result)
                if (!currentCoroutineContext().isActive) throw e
                return result
            }
            if (currentCoroutineContext().isActive) {
                // Only our own job was cancelled: the user pressed Stop. What was recorded is the show so far.
                return withContext(NonCancellable) { mutex.withLock { finishLiveStopped(run) } }
            }
            // The caller was cancelled by the system (service destroyed): the capturer has published the footage;
            // the retry policy decides whether to continue into the same directory or keep it as the recording.
            withContext(NonCancellable) {
                mutex.withLock {
                    running.remove(run.schedule.id)
                    afterLiveFailureLocked(
                        run.schedule, RecordingProblem.STALLED, offline = false,
                        nowMs = nowMs + mark.elapsedNow().inWholeMilliseconds, token = run.token,
                    ) { settleLive(run.job.dir) }
                }
            }
            throw e
        } catch (e: Exception) {
            log.w(e) { "live capture threw" }
            kept = { settleLive(run.job.dir) }
            LiveCaptureOutcome.Failed(RecordingProblem.UNKNOWN, offline = false, bytesKept = 0L)
        } finally {
            withContext(NonCancellable) {
                run.cancelJob.complete()
                _progress.update { it - run.recordingId }
            }
        }
        val now = nowMs + mark.elapsedNow().inWholeMilliseconds
        return withContext(NonCancellable) {
            mutex.withLock {
                running.remove(run.schedule.id)
                when (outcome) {
                    is LiveCaptureOutcome.Done ->
                        finishLiveRow(run.schedule, run.token, LiveFootage(outcome.bytes, outcome.durationMs), null, now)
                    is LiveCaptureOutcome.Failed -> afterLiveFailureLocked(run.schedule, outcome.problem, outcome.offline, now, run.token) {
                        if (outcome.bytesKept > 0L) LiveFootage(outcome.bytesKept, outcome.durationKeptMs) else kept()
                    }
                }
            }
        }
    }

    /** The user stopped a running live recording: the footage is the recording; with none, it is cancelled. */
    private suspend fun finishLiveStopped(run: LiveRun): FireResult {
        val s = run.schedule
        running.remove(s.id)
        val footage = settleLive(run.job.dir)
        if (footage != null) return finishLiveRow(s, run.token, footage, null, clock())
        ledger.release(run.token, FireOutcome.FAILED, RecordingProblem.CANCELLED_BY_USER)
        deleteLiveDir(RecordingLiveLayout.dirNameFor(s.id), run.recordingId)
        alarms.disarm(s.id)
        val endedAt = clock()
        edit(
            schedules = { list -> list.filterNot { it.id == s.id } },
            recordings = { list ->
                list.map {
                    if (it.id == run.recordingId) it.copy(
                        status = RecordingStatus.CANCELLED, problem = RecordingProblem.CANCELLED_BY_USER, retrySource = s, endedAtMs = endedAt,
                    ) else it
                }
            },
        )
        commit()
        return FireResult.Cancelled
    }

    /**
     * A live capture ended early. Retry later inside the slot (continuing into the same directory) while the policy
     * allows; when it does not, or the disk is full, keep what is on disk as a finished recording. [footage] is
     * asked only when that decision is made. [token] null = the claim was already released (restart recovery).
     */
    private suspend fun afterLiveFailureLocked(
        schedule: RecordingSchedule,
        problem: RecordingProblem,
        offline: Boolean,
        nowMs: Long,
        token: String?,
        footage: suspend () -> LiveFootage?,
    ): FireResult {
        val decision = if (problem == RecordingProblem.NO_SPACE) RetryDecision.GiveUp(problem)
        else RecordingSchedulePolicy.afterFailure(schedule, problem, nowMs, offline)
        return when (decision) {
            is RetryDecision.RetryAt -> {
                token?.let { ledger.release(it, FireOutcome.FAILED, problem) }
                removeRecordingRow(recordingIdFor(schedule.id))
                edit(schedules = { list -> list.map { if (it.id == schedule.id) decision.schedule else it } })
                armAt(decision.schedule, nowMs)
                commit()
                FireResult.Retrying(decision.schedule.nextTryMs)
            }
            is RetryDecision.GiveUp -> {
                val kept = footage()
                if (kept != null && kept.bytes > 0L) {
                    finishLiveRow(schedule, token, kept, decision.problem, nowMs)
                } else {
                    token?.let { ledger.release(it, FireOutcome.FAILED, decision.problem) }
                    deleteLiveDir(RecordingLiveLayout.dirNameFor(schedule.id), recordingIdFor(schedule.id))
                    terminalRow(schedule, decision.problem, nowMs, target = null)
                    commit()
                    FireResult.Failed(decision.problem)
                }
            }
        }
    }

    /** The recording is DONE with [footage]; [cutShort] (a problem) says it ended before the show did. */
    private suspend fun finishLiveRow(
        schedule: RecordingSchedule,
        token: String?,
        footage: LiveFootage,
        cutShort: RecordingProblem?,
        nowMs: Long,
    ): FireResult {
        token?.let { ledger.release(it, FireOutcome.DONE) }
        val id = recordingIdFor(schedule.id)
        val base = liveRowFor(schedule, nowMs)
        alarms.disarm(schedule.id)
        edit(
            schedules = { list -> list.filterNot { it.id == schedule.id } },
            recordings = { list ->
                list.filterNot { it.id == id } + base.copy(
                    status = RecordingStatus.DONE, endedAtMs = nowMs, sizeBytes = footage.bytes,
                    durationMs = footage.durationMs, problem = cutShort, retrySource = null,
                )
            },
        )
        liveCapturer?.forget(id)
        keepLastFor(schedule)
        commit()
        return FireResult.Saved
    }

    /** "Keep last N": the extras go after the new one is safely on disk. */
    private suspend fun keepLastFor(s: RecordingSchedule) {
        doc.seriesValues.firstOrNull { it.id == s.seriesRuleId }?.let { rule ->
            deleteRecordings(SeriesExpansion.keepLastToDelete(rule, doc.recordingValues))
        }
    }

    /** Asked once by the saver when the provider declared the size. May delete oldest under DELETE_OLDEST. */
    private suspend fun checkKnownSize(totalBytes: Long, onDiskBytes: Long): KnownSizeDecision = mutex.withLock {
        when (val d = RecordingSpacePolicy.knownSize(files.freeBytes(), totalBytes, onDiskBytes, lowSpacePolicy(), doc.recordingValues)) {
            SpaceDecision.Proceed -> KnownSizeDecision.Continue
            is SpaceDecision.DeleteThenProceed -> {
                deleteRecordings(d.ids)
                commit()
                KnownSizeDecision.Continue
            }
            is SpaceDecision.Refuse -> KnownSizeDecision.Refuse(d.needBytes ?: 0L, d.freeBytes ?: files.freeBytes())
        }
    }

    /** Asked by the saver every ~16 MB. Deletes old recordings if the user chose DELETE_OLDEST. */
    private suspend fun checkSpaceDuringCapture(expectedBytes: Long): RecordingProblem? = mutex.withLock {
        when (val d = RecordingSpacePolicy.duringCapture(files.freeBytes(), expectedBytes, lowSpacePolicy(), doc.recordingValues)) {
            CaptureSpaceDecision.Continue -> null
            is CaptureSpaceDecision.Stop -> d.problem
            is CaptureSpaceDecision.DeleteThenContinue -> {
                deleteRecordings(d.ids)
                commit()
                null
            }
        }
    }

    private suspend fun deleteRecordings(ids: List<String>) {
        for (id in ids) {
            val row = doc.recordingValues.firstOrNull { it.id == id } ?: continue
            deleteFilesOf(row)
            removeRecordingRow(id)
            row.scheduleId?.let { ledger.forget(it) }
        }
    }

    private suspend fun runSave(run: Run, nowMs: Long): FireResult {
        val mark = timeSource.markNow()
        var lastReported = -1L
        val progress: (Long) -> Unit = { bytes ->
            if (lastReported < 0 || bytes - lastReported >= PROGRESS_STEP_BYTES || bytes < lastReported) {
                lastReported = bytes
                _progress.update { it + (run.recordingId to bytes) }
            }
        }
        val outcome: SaveOutcome = try {
            withContext(run.cancelJob) { saver.save(run.request, progress) }
        } catch (e: CancellationException) {
            val stop = withContext(NonCancellable) { mutex.withLock { systemStops[run.schedule.id] } }
            if (stop != null) {
                val result = withContext(NonCancellable) {
                    mutex.withLock { finishSystemStopped(run, stop.problem, nowMs + mark.elapsedNow().inWholeMilliseconds) }
                }
                stop.done.complete(result)
                if (!currentCoroutineContext().isActive) throw e
                return result
            }
            if (currentCoroutineContext().isActive) {
                // Only our own job was cancelled: that is the user's cancel().
                withContext(NonCancellable) { mutex.withLock { finishCancelled(run) } }
                return FireResult.Cancelled
            }
            // The caller was cancelled by the system (service destroyed, process scope torn down), not by
            // the user: release the claim as STALLED so the retry policy re-arms it. Then rethrow.
            withContext(NonCancellable) {
                mutex.withLock {
                    running.remove(run.schedule.id)
                    val partial = files.sizeOf(partPath(run.targetPath))
                    val finishedBytes = files.sizeOf(run.targetPath)
                    if (partial == 0L && finishedBytes > 0L) {
                        // The saver renamed the finished file just before the teardown: track it, do not orphan it.
                        finishDone(run, SaveOutcome.Done(finishedBytes), nowMs + mark.elapsedNow().inWholeMilliseconds, 0L)
                        return@withLock
                    }
                    afterFailureLocked(
                        run.schedule, RecordingProblem.STALLED, offline = false,
                        nowMs = nowMs + mark.elapsedNow().inWholeMilliseconds, written = partial, rangeSupported = true, token = run.token,
                    )
                }
            }
            throw e
        } catch (e: Exception) {
            log.w(e) { "save threw" }
            SaveOutcome.Failed(RecordingProblem.UNKNOWN, offline = false, writtenBytes = 0, rangeSupported = false)
        } finally {
            withContext(NonCancellable) {
                run.cancelJob.complete()
                _progress.update { it - run.recordingId }
            }
        }
        val now = nowMs + mark.elapsedNow().inWholeMilliseconds
        val durationMs = mark.elapsedNow().inWholeMilliseconds
        return withContext(NonCancellable) {
            mutex.withLock {
                running.remove(run.schedule.id)
                when (outcome) {
                    is SaveOutcome.Done -> finishDone(run, outcome, now, durationMs)
                    is SaveOutcome.Failed -> afterFailureLocked(
                        run.schedule, outcome.problem, outcome.offline, now, outcome.writtenBytes, outcome.rangeSupported, run.token,
                        needBytes = outcome.needBytes, freeBytes = outcome.freeBytes,
                    )
                }
            }
        }
    }

    private suspend fun finishDone(run: Run, done: SaveOutcome.Done, nowMs: Long, @Suppress("UNUSED_PARAMETER") elapsedMs: Long): FireResult {
        val s = run.schedule
        ledger.release(run.token, FireOutcome.DONE)
        edit(
            schedules = { list -> list.filterNot { it.id == s.id } },
            recordings = { list ->
                list.map {
                    if (it.id == run.recordingId) it.copy(
                        status = RecordingStatus.DONE, endedAtMs = nowMs, sizeBytes = done.bytes,
                        // A save cut short keeps the note and has no honest duration.
                        durationMs = if (done.stoppedFor == null) run.toMs - run.fromMs else 0L,
                        problem = done.stoppedFor, retrySource = null, problemNeedBytes = null, problemFreeBytes = null,
                    ) else it
                }
            },
        )
        keepLastFor(s)
        commit()
        return FireResult.Saved
    }

    /**
     * The operating system ended a catch-up save ([stopForSystem]): a FAILED row naming why, with Retry (a partial
     * archive download is not a playable recording, and Retry saves it again). A save that had just finished is kept.
     */
    private suspend fun finishSystemStopped(run: Run, problem: RecordingProblem, nowMs: Long): FireResult {
        running.remove(run.schedule.id)
        val partial = files.sizeOf(partPath(run.targetPath))
        val finishedBytes = files.sizeOf(run.targetPath)
        if (partial == 0L && finishedBytes > 0L) return finishDone(run, SaveOutcome.Done(finishedBytes), nowMs, 0L)
        ledger.release(run.token, FireOutcome.FAILED, problem)
        terminalRow(run.schedule, problem, nowMs, run.targetPath)
        commit()
        return FireResult.Failed(problem)
    }

    private suspend fun finishCancelled(run: Run) {
        val s = run.schedule
        running.remove(s.id)
        ledger.release(run.token, FireOutcome.FAILED, RecordingProblem.CANCELLED_BY_USER)
        val endedAt = clock()
        deletePartial(run.targetPath)
        // The saver may have renamed the finished file just before the cancel landed: nothing tracks it now.
        files.delete(run.targetPath)
        alarms.disarm(s.id)
        edit(
            schedules = { list -> list.filterNot { it.id == s.id } },
            recordings = { list ->
                list.map {
                    if (it.id == run.recordingId) it.copy(
                        status = RecordingStatus.CANCELLED, problem = RecordingProblem.CANCELLED_BY_USER, retrySource = s, endedAtMs = endedAt,
                    ) else it
                }
            },
        )
        commit()
    }

    /** A failure the retry policy should judge: try again later, or give up. */
    private suspend fun afterFailureLocked(
        schedule: RecordingSchedule,
        problem: RecordingProblem,
        offline: Boolean,
        nowMs: Long,
        written: Long,
        rangeSupported: Boolean,
        token: String? = null,
        needBytes: Long? = null,
        freeBytes: Long? = null,
    ): FireResult {
        token?.let { ledger.release(it, FireOutcome.FAILED, problem) }
        val recordingId = recordingIdFor(schedule.id)
        val target = rowTarget(recordingId)
        return when (val d = RecordingSchedulePolicy.afterFailure(schedule, problem, nowMs, offline)) {
            is RetryDecision.RetryAt -> {
                removeRecordingRow(recordingId)
                edit(schedules = { list -> list.map { if (it.id == schedule.id) d.schedule else it } })
                // Resume only if the server will honour it; otherwise a stale partial would just be rewritten.
                if (target != null && !(written > 0 && rangeSupported)) deletePartial(target)
                armAt(d.schedule, nowMs)
                commit()
                FireResult.Retrying(d.schedule.nextTryMs)
            }
            is RetryDecision.GiveUp -> {
                terminalRow(schedule, d.problem, nowMs, target, needBytes, freeBytes)
                commit()
                FireResult.Failed(d.problem)
            }
        }
    }

    private fun rowTarget(recordingId: String): String? =
        doc.recordingValues.firstOrNull { it.id == recordingId }?.let { files.pathFor(it.fileName) }

    private suspend fun failTerminal(schedule: RecordingSchedule, token: String, problem: RecordingProblem, nowMs: Long): FireResult {
        ledger.release(token, FireOutcome.FAILED, problem)
        terminalRow(schedule, problem, nowMs, rowTarget(recordingIdFor(schedule.id)))
        commit()
        return FireResult.Failed(problem)
    }

    /** Removes the schedule and leaves a FAILED row the UI can show and Retry can restart. */
    private suspend fun terminalRow(
        schedule: RecordingSchedule, problem: RecordingProblem, nowMs: Long, target: String?,
        needBytes: Long? = null, freeBytes: Long? = null,
    ) {
        val id = recordingIdFor(schedule.id)
        alarms.disarm(schedule.id)
        if (target != null) deletePartial(target)
        val previous = doc.recordingValues.firstOrNull { it.id == id }
        val row = (previous ?: Recording(
            id = id, scheduleId = schedule.id, channelKey = schedule.channel.key, channelName = schedule.channel.name,
            title = schedule.title, episode = schedule.episode, description = schedule.description,
            programmeStartMs = schedule.programmeStartMs, programmeEndMs = schedule.programmeEndMs,
            startedAtMs = nowMs, endedAtMs = nowMs, status = RecordingStatus.FAILED, mode = schedule.mode,
            fileName = fileNameFor(schedule, null), seriesRuleId = schedule.seriesRuleId,
        )).copy(
            status = RecordingStatus.FAILED, problem = problem, endedAtMs = nowMs, retrySource = schedule,
            problemNeedBytes = needBytes, problemFreeBytes = freeBytes,
        )
        edit(
            schedules = { list -> list.filterNot { it.id == schedule.id } },
            recordings = { list -> list.filterNot { it.id == id } + row },
        )
    }

    private fun fileNameFor(schedule: RecordingSchedule, firstCandidate: String?): String {
        if (schedule.mode == CaptureMode.LIVE) return RecordingLiveLayout.fileNameFor(schedule.id)
        val ext = if (firstCandidate?.substringBefore('?')?.lowercase()?.endsWith(".mp4") == true) "mp4" else "ts"
        val base = buildString {
            for (c in schedule.title) append(if (c.isLetterOrDigit() || c == ' ' || c == '-') c else '_')
        }.trim().take(60).ifBlank { "recording" }
        return "$base-${schedule.programmeStartMs}.$ext"
    }

    private companion object {
        /** Every extension [fileNameFor] can give a saved file. */
        val SAVE_EXTENSIONS = listOf("ts", "mp4")
        const val STATE_FILE = "recordings.json"
        /** v1 only: read once to migrate into the document, then retired. */
        const val LEDGER_FILE = "recordings-ledger.json"
        const val OVERDUE_REARM_DELAY_MS = 5_000L
        const val PROGRESS_STEP_BYTES = 256L * 1024
        const val DELETE_WAIT_MS = 5_000L
        const val DELETE_POLL_MS = 10L
    }
}
