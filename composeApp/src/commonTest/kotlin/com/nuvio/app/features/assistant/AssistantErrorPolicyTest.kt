package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.api.RetryRule
import com.nuvio.app.features.assistant.internal.AssistantErrorPolicy
import com.nuvio.app.features.assistant.internal.ErrorDecision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssistantErrorPolicyTest {
    private fun shown(status: Int, code: String?): ErrorDecision.Show =
        assertIs<ErrorDecision.Show>(AssistantErrorPolicy.onModelError(status, code))

    @Test
    fun `not eligible is E1 with plans and disconnect and no retry`() {
        val d = shown(403, "subscription_sharing_user_not_eligible")
        assertEquals(FailureCopy.E1_NOT_ELIGIBLE, d.failure.copy, "E1")
        assertEquals(listOf(FailureAction.SEE_PLANS, FailureAction.DISCONNECT), d.failure.actions, "actions")
        assertEquals(RetryRule.Never, d.failure.retry, "no retry loop")
        assertFalse(d.clearCredentials, "keeps the session")
    }

    @Test
    fun `usage limit is E2 with manage usage and no invented reset time`() {
        val d = shown(429, "subscription_sharing_usage_limit_exceeded")
        assertEquals(FailureCopy.E2_USAGE_LIMIT, d.failure.copy, "E2")
        assertTrue(FailureAction.MANAGE_USAGE in d.failure.actions, "manage usage")
        assertNull(d.failure.resetAtMs, "OpenAI documents no reset field")
    }

    @Test
    fun `usage or user unavailable is E3 with 2 s and 8 s backoff`() {
        for (code in listOf("subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable")) {
            val d = shown(503, code)
            assertEquals(FailureCopy.E3_UNAVAILABLE, d.failure.copy, code)
            assertEquals(RetryRule.Backoff(listOf(2_000L, 8_000L)), d.failure.retry, code)
            assertFalse(d.clearCredentials, "credentials preserved")
        }
    }

    @Test
    fun `invalid user refreshes once before asking to sign in again`() {
        assertEquals(ErrorDecision.RefreshThenRetry, AssistantErrorPolicy.onModelError(401, "subscription_sharing_invalid_user"), "refresh first")
        val again = assertIs<ErrorDecision.Show>(AssistantErrorPolicy.onModelError(401, "subscription_sharing_invalid_user", refreshedAlready = true))
        assertEquals(FailureCopy.E4_SIGNED_OUT, again.failure.copy, "E4 after a refresh did not help")
        assertFalse(again.clearCredentials, "not a confirmed revocation")
        assertEquals(ErrorDecision.RefreshThenRetry, AssistantErrorPolicy.onModelError(401, null), "pre-stream 401 too")
    }

    @Test
    fun `a terminal refresh error clears tokens and a temporary one does not`() {
        for (code in listOf("invalid_grant", "refresh_token_reused", "refresh_token_expired", "token_expired")) {
            val d = assertIs<ErrorDecision.Show>(AssistantErrorPolicy.onRefreshError(code))
            assertEquals(FailureCopy.E4_SIGNED_OUT, d.failure.copy, code)
            assertTrue(d.clearCredentials, code)
        }
        val temporary = assertIs<ErrorDecision.Show>(AssistantErrorPolicy.onRefreshError(null))
        assertFalse(temporary.clearCredentials, "network hiccup keeps credentials")
        assertEquals(FailureCopy.E3_UNAVAILABLE, temporary.failure.copy, "temporary")
    }

    @Test
    fun `web search refused retries once without it and other capability errors are not retried`() {
        assertEquals(
            ErrorDecision.RetryWithoutWebSearch,
            AssistantErrorPolicy.onModelError(400, "subscription_sharing_unsupported_capability", param = "tools[1].web_search", webSearchRequested = true),
            "§3.2",
        )
        val other = assertIs<ErrorDecision.Show>(AssistantErrorPolicy.onModelError(400, "subscription_sharing_unsupported_capability", param = "model"))
        assertEquals(RetryRule.Never, other.failure.retry, "same body never re-sent")
        assertEquals(FailureCopy.X1_REQUEST_REFUSED, shown(403, "subscription_sharing_route_not_supported").failure.copy, "route")
        assertEquals(FailureCopy.X1_REQUEST_REFUSED, shown(403, "chatpass_v2_scope_not_authorized").failure.copy, "chatpass")
    }

    @Test
    fun `statuses without a code still end in a card`() {
        assertEquals(FailureCopy.E3_UNAVAILABLE, shown(502, null).failure.copy, "5xx")
        assertEquals(FailureCopy.E2_USAGE_LIMIT, shown(429, null).failure.copy, "429")
        assertEquals(FailureCopy.X1_REQUEST_REFUSED, shown(403, null).failure.copy, "pre-stream policy block")
    }

    @Test
    fun `tuvora tool codes map to T1 to T7 and an unknown code is never empty`() {
        val t1 = AssistantErrorPolicy.onToolError("rate_limited", retryAfterSeconds = 30)
        assertEquals(FailureCopy.T1_RATE_LIMITED, t1.copy, "T1")
        assertEquals(30, t1.retryAfterSeconds, "countdown")
        assertEquals(FailureCopy.T2_TUVORA_DOWN, AssistantErrorPolicy.onToolError("busy_try_again").copy, "T2")
        assertEquals(FailureCopy.T3_PROVIDER_UNREACHABLE, AssistantErrorPolicy.onToolError("addon_unreachable").copy, "T3")
        assertEquals(FailureCopy.T4_PROVIDER_REFUSED, AssistantErrorPolicy.onToolError("provider_blocked").copy, "T4")
        assertEquals(FailureCopy.T5_NOT_EDITABLE, AssistantErrorPolicy.onToolError("collections_not_editable").copy, "T5")
        assertEquals(FailureCopy.T6_TOO_MUCH, AssistantErrorPolicy.onToolError("group_limit").copy, "T6")
        assertEquals(FailureCopy.T7_NOT_IN_REGION, AssistantErrorPolicy.onToolError("service_unavailable_in_region").copy, "T7")
        val unknown = AssistantErrorPolicy.onToolError("something_new")
        assertEquals(FailureCopy.T2_TUVORA_DOWN, unknown.copy, "unknown is a failure card")
        assertEquals(listOf(FailureAction.TRY_AGAIN), unknown.actions, "with Try again")
    }
}
