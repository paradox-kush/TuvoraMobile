package com.nuvio.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 12-10 ANR study: AppExitReporter's run-context writes used SharedPreferences `apply()`, whose pending work Android
 * drains on the main thread when a job or service stops (QueuedWork.processPendingWork ANRs). Every write now goes
 * through the reporter's own writer thread with `commit()`. This pins it: no `apply()` may come back.
 */
class AppExitReporterWritesTest {

    @Test
    fun runContextWritesNeverUseApply() {
        val source = File("src/androidMain/kotlin/com/nuvio/app/AppExitReporter.kt").readText()
        assertEquals(0, Regex("""\.apply\(\)""").findAll(source).count(), "apply() calls in AppExitReporter")
    }
}
