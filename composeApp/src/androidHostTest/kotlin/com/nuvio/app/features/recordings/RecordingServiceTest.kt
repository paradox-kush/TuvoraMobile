package com.nuvio.app.features.recordings

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.nuvio.app.features.recordings.api.FireResult
import com.nuvio.app.features.recordings.api.ListingInfo
import com.nuvio.app.features.recordings.api.Recording
import com.nuvio.app.features.recordings.api.RecordingCapabilities
import com.nuvio.app.features.recordings.api.RecordingChannel
import com.nuvio.app.features.recordings.api.RecordingSchedule
import com.nuvio.app.features.recordings.api.CaptureMode
import com.nuvio.app.features.recordings.api.RecordingStatus
import com.nuvio.app.features.recordings.api.ArmKind
import com.nuvio.app.features.recordings.api.LiveCaptureJob
import com.nuvio.app.features.recordings.api.LiveCaptureOutcome
import com.nuvio.app.features.recordings.api.LiveFootage
import com.nuvio.app.features.recordings.api.RecordingAlarms
import com.nuvio.app.features.recordings.api.RecordingFiles
import com.nuvio.app.features.recordings.api.RecordingLiveCapturer
import com.nuvio.app.features.recordings.api.RecordingProblem
import com.nuvio.app.features.recordings.internal.RecordingsCodec
import com.nuvio.app.features.recordings.internal.RecordingsDocument
import com.nuvio.app.features.recordings.internal.RecordingsRepository
import com.nuvio.app.features.recordings.internal.StoredRow
import kotlinx.coroutines.awaitCancellation
import com.nuvio.app.features.recordings.api.RecordingsAccess
import com.nuvio.app.features.recordings.api.RecordingsPort
import com.nuvio.app.features.recordings.api.RecordingsState
import com.nuvio.app.features.recordings.api.ScheduleResult
import com.nuvio.app.features.recordings.internal.AndroidRecordingAlarms
import com.nuvio.app.features.recordings.internal.RecordingService
import com.nuvio.app.features.recordings.internal.RecordingSystemReceiver
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private class FakePort(
    stateFlow: MutableStateFlow<RecordingsState> = MutableStateFlow(RecordingsState()),
    val progressFlow: MutableStateFlow<Map<String, Long>> = MutableStateFlow(emptyMap()),
    val onFire: suspend (String) -> FireResult = { FireResult.Saved },
    val onRearm: suspend () -> Unit = {},
    val onSystemStop: suspend (String, RecordingProblem) -> FireResult = { _, p -> FireResult.Failed(p) },
) : RecordingsPort {
    val cancelled = ArrayList<String>()
    val fired = java.util.Collections.synchronizedList(ArrayList<String>())
    val systemStops = java.util.Collections.synchronizedList(ArrayList<Pair<String, RecordingProblem>>())
    override suspend fun stopForSystem(scheduleId: String, problem: RecordingProblem): FireResult {
        systemStops += scheduleId to problem
        return onSystemStop(scheduleId, problem)
    }
    override val state: StateFlow<RecordingsState> = stateFlow
    override val capabilities = RecordingCapabilities.ANDROID
    override fun playableUri(recording: Recording): String? = null
    override val progress: StateFlow<Map<String, Long>> = progressFlow
    override suspend fun start(nowMs: Long) {}
    override suspend fun scheduleProgramme(channel: RecordingChannel, title: String, episode: String?, description: String?, startMs: Long, endMs: Long, nowMs: Long): ScheduleResult = ScheduleResult.CannotRecord
    override suspend fun addSeriesRule(channel: RecordingChannel, title: String, keepLast: Int, listings: List<ListingInfo>, nowMs: Long, onlyNew: Boolean): List<RecordingSchedule> = emptyList()
    override suspend fun expandSeries(ruleId: String, listings: List<ListingInfo>, nowMs: Long): List<RecordingSchedule> = emptyList()
    override suspend fun removeSeriesRule(ruleId: String, cancelUpcoming: Boolean) {}
    override suspend fun saveRule(rule: com.nuvio.app.features.recordings.api.RecordingRule) {}
    override suspend fun applyRule(ruleId: String, candidates: List<com.nuvio.app.features.recordings.api.RuleCandidate>, nowMs: Long): List<RecordingSchedule> = emptyList()
    override suspend fun skip(scheduleId: String) {}
    override suspend fun cancel(scheduleId: String) { cancelled += scheduleId }
    override suspend fun deleteRecording(id: String) {}
    override suspend fun retry(recordingId: String, nowMs: Long) {}
    override suspend fun rearmAll(nowMs: Long) = onRearm()
    override suspend fun overdueIds(nowMs: Long): List<String> = emptyList()
    override suspend fun sweepOverdue(nowMs: Long) {}
    override suspend fun fire(scheduleId: String, nowMs: Long): FireResult { fired += scheduleId; return onFire(scheduleId) }
}

/** Android refuses the foreground start (no exemption in the background). */
private class RefusedRecordingService : RecordingService() {
    override fun enterForeground(notification: android.app.Notification) {
        throw IllegalStateException("ForegroundServiceStartNotAllowedException")
    }
}

/** Plain in-memory files for a real repository; a live recording's pieces live under its directory. */
private class MemoryFiles : RecordingFiles {
    val texts = java.util.concurrent.ConcurrentHashMap<String, String>()
    override suspend fun read(name: String) = texts[name]
    override suspend fun write(name: String, text: String) { texts[name] = text }
    override suspend fun keepAside(name: String) { texts.remove(name) }
    override fun pathFor(fileName: String) = "/rec/$fileName"
    override fun freeBytes() = 100L * 1024 * 1024 * 1024
    override fun sizeOf(path: String) = 0L
    override suspend fun delete(path: String) {}
}

private class NoAlarms : RecordingAlarms {
    override fun arm(scheduleId: String, atMs: Long) = ArmKind.EXACT
    override fun disarm(scheduleId: String) {}
    override fun exactAllowed() = true
}

/** Records until cancelled; [started] opens when the capture is running; what was written settles to [footage]. */
private class BlockingCapturer(private val footage: LiveFootage) : RecordingLiveCapturer {
    val started = java.util.concurrent.CountDownLatch(1)
    override suspend fun capture(req: LiveCaptureJob, progress: (bytes: Long, durationMs: Long) -> Unit): LiveCaptureOutcome {
        started.countDown()
        awaitCancellation()
    }
    override suspend fun settle(dir: String): LiveFootage = footage
}

/** Counts the foreground promotions and progress refreshes the real service performs. */
private class CountingRecordingService : RecordingService() {
    var startForegroundCalls = 0
    var refreshCalls = 0
    var refreshedIds = ArrayList<Int>()
    override val notificationIntervalMs: Long get() = 20L
    override fun enterForeground(notification: android.app.Notification) {
        startForegroundCalls++
        super.enterForeground(notification)
    }
    override fun refresh(notification: android.app.Notification) {
        refreshCalls++
        super.refresh(notification)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingServiceTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private fun intent(action: String, id: String) =
        Intent(app, RecordingService::class.java).setAction(action).putExtra(AndroidRecordingAlarms.EXTRA_SCHEDULE_ID, id)

    private fun awaitStopped(shadow: org.robolectric.shadows.ShadowService): Boolean {
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (shadow.isStoppedBySelf) return true
            Thread.sleep(20)
        }
        return false
    }

    @Test
    fun `a stale notification Cancel for nothing running stops the service`() {
        val port = FakePort().also { RecordingsAccess.register(it) }
        val ctl = Robolectric.buildService(RecordingService::class.java, intent(RecordingService.ACTION_CANCEL, "gone")).create()
        ctl.startCommand(0, 7)
        val shadow = shadowOf(ctl.get())
        assertTrue(awaitStopped(shadow), "the service must not stay started with nothing to do")
        assertEquals(listOf("gone"), port.cancelled)
    }

    @Test
    fun `the service stops itself with the latest start id not blindly`() {
        RecordingsAccess.register(FakePort())
        val ctl = Robolectric.buildService(RecordingService::class.java, intent(RecordingService.ACTION_FIRE, "s1")).create()
        ctl.startCommand(0, 3)
        val shadow = shadowOf(ctl.get())
        assertTrue(awaitStopped(shadow))
        assertEquals(3, shadow.stopSelfId, "stopSelf(startId): a newer start must not be killed by an older finish")
    }

    @Test
    fun `an exception in rearmAll is contained and the broadcast is always finished`() = runBlocking {
        var finished = 0
        RecordingSystemReceiver.rearmAndFinish(FakePort(onRearm = { throw IOException("disk") }), 1L) { finished++ }
        assertEquals(1, finished)
    }

    @Test
    fun `cancellation in rearmAll is rethrown and the broadcast still finished`() = runBlocking {
        var finished = 0
        assertFailsWith<CancellationException> {
            RecordingSystemReceiver.rearmAndFinish(FakePort(onRearm = { throw CancellationException("x") }), 1L) { finished++ }
        }
        assertEquals(1, finished)
    }

    @Test
    fun `progress samples refresh the notification and startForeground is called once per start`() {
        val recording = Recording(
            id = "r1", scheduleId = "s1", channelKey = "c", channelName = "C", title = "Show", episode = null,
            description = null, programmeStartMs = 0, programmeEndMs = 3_600_000, startedAtMs = 0, endedAtMs = null,
            status = RecordingStatus.RECORDING, mode = CaptureMode.values().first(), fileName = "f.ts",
        )
        val progress = MutableStateFlow<Map<String, Long>>(emptyMap())
        val release = java.util.concurrent.CountDownLatch(1)
        RecordingsAccess.register(
            FakePort(
                stateFlow = MutableStateFlow(RecordingsState(recordings = listOf(recording))),
                progressFlow = progress,
                onFire = { release.await(5, java.util.concurrent.TimeUnit.SECONDS); FireResult.Saved },
            ),
        )
        val ctl = Robolectric.buildService(CountingRecordingService::class.java, intent(RecordingService.ACTION_FIRE, "s1")).create()
        ctl.startCommand(0, 1)
        val service = ctl.get()
        for (i in 1..6) {
            progress.value = mapOf("r1" to i * 1_000_000L)
            Thread.sleep(80)
            shadowOf(Looper.getMainLooper()).idle()
        }
        release.countDown()
        assertTrue(service.refreshCalls >= 2, "progress must be pushed through notify, got ${service.refreshCalls}")
        assertEquals(1, service.startForegroundCalls, "startForeground once per start, never per progress sample")
        awaitStopped(shadowOf(service))
    }

    // ---- stopped or refused by Android (owner request 12-13: handle a recording that cannot run, gracefully) ------

    private fun showSchedule(id: String = "s1", startMs: Long = System.currentTimeMillis() - 600_000L) = RecordingSchedule(
        id = id, channel = RecordingChannel(key = "c", sourceId = "src", name = "C", logo = null, liveUrl = "http://example.invalid/live.ts"),
        title = "Show", episode = null, description = null, programmeStartMs = startMs, programmeEndMs = startMs + 3_600_000L,
        mode = CaptureMode.LIVE, preMs = 0L, postMs = 0L,
    )

    private fun notificationTitles(): List<String> {
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        return shadowOf(manager).allNotifications.mapNotNull { it.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() }
    }

    @Test
    fun `a foreground start Android refuses marks the recording as refused names the programme and stops`() {
        val port = FakePort(stateFlow = MutableStateFlow(RecordingsState(schedules = listOf(showSchedule())))).also { RecordingsAccess.register(it) }
        val ctl = Robolectric.buildService(RefusedRecordingService::class.java, intent(RecordingService.ACTION_FIRE, "s1")).create()
        ctl.startCommand(0, 1)
        assertTrue(awaitStopped(shadowOf(ctl.get())), "the service must not stay started")
        assertEquals(listOf("s1" to RecordingProblem.BACKGROUND_REFUSED), port.systemStops.toList())
        assertTrue(port.fired.isEmpty(), "nothing is captured without the foreground")
        assertTrue("Couldn't record Show" in notificationTitles(), "the notification names the programme: ${notificationTitles()}")
    }

    @Test
    fun `onTimeout ends every running recording with the time-limit reason and stops within the grace period`() {
        val release = java.util.concurrent.CountDownLatch(1)
        val port = FakePort(
            stateFlow = MutableStateFlow(RecordingsState(schedules = listOf(showSchedule()))),
            onFire = { release.await(5, java.util.concurrent.TimeUnit.SECONDS); FireResult.Saved },
            onSystemStop = { _, _ -> release.countDown(); FireResult.Saved },
        ).also { RecordingsAccess.register(it) }
        val ctl = Robolectric.buildService(RecordingService::class.java, intent(RecordingService.ACTION_FIRE, "s1")).create()
        ctl.startCommand(0, 1)
        val service = ctl.get()
        val end = System.currentTimeMillis() + 3_000
        while (port.fired.isEmpty() && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        service.onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertTrue(awaitStopped(shadowOf(service)), "Android allows only seconds after onTimeout")
        assertEquals(listOf("s1" to RecordingProblem.TIME_LIMIT), port.systemStops.toList())
        assertTrue("Recording of Show stopped" in notificationTitles(), "the notification names the programme: ${notificationTitles()}")
    }

    /** End to end with the real repository: the dataSync budget ends a live recording, and the footage stays as a recording that says why. */
    @Test
    fun `onTimeout finalizes a live recording and marks it with the time limit`() {
        val schedule = showSchedule()
        val files = MemoryFiles().apply {
            texts["recordings.json"] = RecordingsCodec.encode(RecordingsDocument(schedules = listOf(StoredRow.of(schedule))))
        }
        val capturer = BlockingCapturer(LiveFootage(bytes = 8_000_000L, durationMs = 120_000L))
        val repo = RecordingsRepository(
            files = files, alarms = NoAlarms(), saver = object : com.nuvio.app.features.recordings.api.RecordingSaver {
                override suspend fun save(req: com.nuvio.app.features.recordings.api.SaveRequest, progress: (Long) -> Unit):
                    com.nuvio.app.features.recordings.api.SaveOutcome = error("a live recording never goes through the saver")
            },
            capabilities = RecordingCapabilities.ANDROID, liveCapturer = capturer,
        )
        RecordingsAccess.register(repo)
        val ctl = Robolectric.buildService(RecordingService::class.java, intent(RecordingService.ACTION_FIRE, "s1")).create()
        ctl.startCommand(0, 1)
        val service = ctl.get()
        assertTrue(capturer.started.await(5, java.util.concurrent.TimeUnit.SECONDS), "the capture started")
        service.onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertTrue(awaitStopped(shadowOf(service)))
        val row = repo.state.value.recordings.single()
        assertEquals(RecordingStatus.DONE, row.status, "what was recorded is kept")
        assertEquals(RecordingProblem.TIME_LIMIT, row.problem, "the row says Android's limit ended it")
        assertEquals(8_000_000L, row.sizeBytes)
        assertTrue(repo.state.value.schedules.isEmpty(), "not re-armed: the same limit would stop it again")
        val saved = RecordingsCodec.decode(files.texts["recordings.json"])!!
        assertEquals(RecordingProblem.TIME_LIMIT, saved.recordingValues.single().problem, "persisted before the service stopped")
    }
}
