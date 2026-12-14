package com.nuvio.app.features.recordings

import com.nuvio.app.features.recordings.api.FireResult
import com.nuvio.app.features.recordings.api.RecordingProblem
import com.nuvio.app.features.recordings.internal.RecordingStopCause
import com.nuvio.app.features.recordings.internal.RecordingSystemStopPolicy
import kotlin.test.Test
import kotlin.test.assertEquals

/** Owner request 12-13: a recording Android would not run says so, naming the programme, never silently. */
class RecordingSystemStopPolicyTest {

    @Test
    fun `each stop cause maps to the problem the Recordings screen explains`() {
        assertEquals(RecordingProblem.BACKGROUND_REFUSED, RecordingSystemStopPolicy.problemFor(RecordingStopCause.FOREGROUND_REFUSED))
        assertEquals(RecordingProblem.TIME_LIMIT, RecordingSystemStopPolicy.problemFor(RecordingStopCause.TIME_LIMIT))
    }

    @Test
    fun `a refused start names the programme and says Android did not allow it`() {
        val n = RecordingSystemStopPolicy.notice(RecordingStopCause.FOREGROUND_REFUSED, "Match of the Day", FireResult.Failed(RecordingProblem.BACKGROUND_REFUSED))
        assertEquals("Couldn't record Match of the Day", n.title)
        assertEquals("Android didn't let Tuvora record in the background. Open Recordings to retry.", n.text)
    }

    @Test
    fun `the time limit with footage kept says the part recorded so far is saved`() {
        val n = RecordingSystemStopPolicy.notice(RecordingStopCause.TIME_LIMIT, "The News", FireResult.Saved)
        assertEquals("Recording of The News stopped", n.title)
        assertEquals("Android's daily background limit was reached. The part recorded so far is saved.", n.text)
    }

    @Test
    fun `the time limit with nothing kept never claims something was saved`() {
        val n = RecordingSystemStopPolicy.notice(RecordingStopCause.TIME_LIMIT, "The News", FireResult.Failed(RecordingProblem.TIME_LIMIT))
        assertEquals("Android's daily background limit was reached before anything was recorded. Open Recordings to retry.", n.text)
    }

    @Test
    fun `without a title the notice still reads as a sentence`() {
        assertEquals("Couldn't record a scheduled programme", RecordingSystemStopPolicy.notice(RecordingStopCause.FOREGROUND_REFUSED, null, null).title)
        assertEquals("Recording stopped", RecordingSystemStopPolicy.notice(RecordingStopCause.TIME_LIMIT, " ", null).title)
    }

    @Test
    fun `a start refused because the daily budget is spent is the time limit not a background refusal`() {
        assertEquals(RecordingStopCause.TIME_LIMIT, RecordingSystemStopPolicy.causeOfRefusal("Time limit already exhausted for foreground service type dataSync"))
        assertEquals(RecordingStopCause.FOREGROUND_REFUSED, RecordingSystemStopPolicy.causeOfRefusal("startForegroundService() not allowed due to mAllowStartForeground false"))
        assertEquals(RecordingStopCause.FOREGROUND_REFUSED, RecordingSystemStopPolicy.causeOfRefusal(null))
    }
}
