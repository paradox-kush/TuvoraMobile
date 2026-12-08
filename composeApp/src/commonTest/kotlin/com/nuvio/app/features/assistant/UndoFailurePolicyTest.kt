package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.internal.AssistantErrorPolicy
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Kept from the earlier partial twin (TurnContextPolicyTest), whose other cases now live in the full port of
 * NuvioDesktop's TurnContextAndUndoTest. This one checks the policy directly; Desktop covers it through the controller.
 */
class UndoFailurePolicyTest {
    @Test
    fun `a refused undo is U1 with OK and no retry`() {
        val f = AssistantErrorPolicy.undoChanged()
        assertEquals(FailureCopy.U1_UNDO_CHANGED, f.copy)
        assertEquals(listOf(FailureAction.OK), f.actions)
    }
}
