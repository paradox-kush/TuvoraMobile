package com.nuvio.app.features.recordings.api

import com.nuvio.app.features.common.lifecycle.Disposable
import com.nuvio.app.features.recordings.internal.KotlinxRuleCalendar
import com.nuvio.app.features.recordings.internal.RecordingRulesRunner
import io.ktor.util.date.GMTDate
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** How a rule's last evaluation ended. Shown on the rule: a guide that could not be read is never "nothing found". */
sealed interface RuleEvaluation {
    data class Scheduled(val created: Int) : RuleEvaluation
    data object GuideUnreadable : RuleEvaluation
}

/** What screens use to make rules take effect now and to show how each rule's last evaluation went. */
interface RecordingRulesPort {
    val results: StateFlow<Map<String, RuleEvaluation>>

    /** Evaluates [ruleId] (or every rule, when null) on the rules' own scope. Event-driven: a save, a screen opening. */
    fun evaluateSoon(ruleId: String? = null)
}

/**
 * The api-level factory and registry of recording-rule evaluation. [install] is called once at the composition
 * root with the recordings port and the guide Live TV provides; it starts listening for guide changes and
 * publishes a [RecordingRulesPort]. The returned [Disposable] stops the listening.
 */
object RecordingRules {
    private val current = atomic<RecordingRulesPort?>(null)

    fun current(): RecordingRulesPort? = current.value

    fun install(port: RecordingsPort, guide: RecordingRuleGuide): Disposable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val runner = RecordingRulesRunner(port, guide, KotlinxRuleCalendar(), clock = { GMTDate().timestamp })
        val job = runner.start(scope)
        val published = object : RecordingRulesPort {
            override val results: StateFlow<Map<String, RuleEvaluation>> = runner.results
            override fun evaluateSoon(ruleId: String?) {
                scope.launch {
                    try {
                        if (ruleId == null) runner.evaluateAll() else runner.evaluate(ruleId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Each rule records its own outcome; nothing else to report.
                    }
                }
            }
        }
        current.value = published
        return Disposable {
            job.cancel()
            if (current.value === published) current.value = null
        }
    }
}
