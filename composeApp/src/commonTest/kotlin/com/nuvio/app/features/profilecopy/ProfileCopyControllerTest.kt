package com.nuvio.app.features.profilecopy

import com.nuvio.app.features.profilecopy.api.ProfileCopyCandidate
import com.nuvio.app.features.profilecopy.api.ProfileCopyChoices
import com.nuvio.app.features.profilecopy.api.ProfileCopyController
import com.nuvio.app.features.profilecopy.api.ProfileCopyFailure
import com.nuvio.app.features.profilecopy.api.ProfileCopyRequest
import com.nuvio.app.features.profilecopy.api.ProfileCopyResult
import com.nuvio.app.features.profilecopy.api.ProfileSettingsCopier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileCopyControllerTest {
    private val primary = ProfileCopyCandidate(1, "Dad", isPrimary = true)
    private val kid = ProfileCopyCandidate(2, "Kid", isPrimary = false)
    private val guest = ProfileCopyCandidate(3, "Guest", isPrimary = false)
    private val all = listOf(guest, kid, primary)

    private class FakeCopier(var answer: ProfileCopyResult = ProfileCopyResult.Copied) : ProfileSettingsCopier {
        val requests = mutableListOf<ProfileCopyRequest>()
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun copy(request: ProfileCopyRequest): ProfileCopyResult {
            requests += request
            gate?.await()
            return answer
        }
    }

    @Test
    fun `sources exclude the target and the primary is preselected`() {
        val sources = ProfileCopyChoices.sources(3, all)
        assertEquals(listOf(1, 2), sources.map { it.profileId })
        assertEquals(1, ProfileCopyChoices.defaultSource(sources))
        assertEquals(2, ProfileCopyChoices.defaultSource(ProfileCopyChoices.sources(1, all)))
        assertNull(ProfileCopyChoices.defaultSource(emptyList()))
        assertFalse(ProfileCopyChoices.canOffer(1, listOf(primary)))
        assertTrue(ProfileCopyChoices.canOffer(1, all))
    }

    @Test
    fun `a confirmed copy sends the chosen source and closes with the success names`() = runTest {
        val copier = FakeCopier()
        val c = ProfileCopyController(this, copier)
        c.open(guest, all)
        c.selectSource(2)
        c.toggleApiKeys()
        c.confirm()
        advanceUntilIdle()
        assertEquals(listOf(ProfileCopyRequest(2, 3, copyApiKeys = true)), copier.requests)
        assertFalse(c.state.value.isOpen)
        assertEquals("Kid" to "Guest", c.state.value.copied)
        c.consumeSuccess()
        assertNull(c.state.value.copied)
    }

    @Test
    fun `a failure stays in the dialog with its reason and Retry runs the copy again`() = runTest {
        val copier = FakeCopier(ProfileCopyResult.Failed(ProfileCopyFailure.Unavailable))
        val c = ProfileCopyController(this, copier)
        c.open(guest, all)
        c.confirm()
        advanceUntilIdle()
        assertTrue(c.state.value.isOpen)
        assertFalse(c.state.value.isCopying)
        assertEquals(ProfileCopyFailure.Unavailable, c.state.value.failure)
        copier.answer = ProfileCopyResult.Copied
        c.confirm()
        advanceUntilIdle()
        assertEquals(2, copier.requests.size)
        assertFalse(c.state.value.isOpen)
    }

    @Test
    fun `a copy that never answers ends at the deadline instead of spinning`() = runTest {
        val copier = FakeCopier().apply { gate = CompletableDeferred() }
        val c = ProfileCopyController(this, copier, deadlineMs = 1_000)
        c.open(guest, all)
        c.confirm()
        advanceTimeBy(500)
        assertTrue(c.state.value.isCopying)
        advanceTimeBy(600)
        advanceUntilIdle()
        assertFalse(c.state.value.isCopying)
        assertEquals(ProfileCopyFailure.TimedOut, c.state.value.failure)
    }

    @Test
    fun `cancel and a second press are ignored while copying`() = runTest {
        val copier = FakeCopier().apply { gate = CompletableDeferred() }
        val c = ProfileCopyController(this, copier)
        c.open(guest, all)
        c.confirm()
        c.confirm()
        c.dismiss()
        c.selectSource(2)
        assertTrue(c.state.value.isOpen)
        assertEquals(1, c.state.value.selectedSourceId)
        copier.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, copier.requests.size)
    }

    @Test
    fun `nothing to copy from means no copy button`() = runTest {
        val c = ProfileCopyController(this, FakeCopier())
        c.open(primary, listOf(primary))
        assertFalse(c.state.value.canCopy)
        c.confirm()
        assertTrue(c.state.value.isOpen)
    }
}
