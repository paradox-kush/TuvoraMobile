package com.nuvio.app.features.iptv

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * UX360 / DR-64 through the real add path. Written red first: before the check, adding a login that was already
 * saved replaced it (name and content choices gone) with no question.
 */
class PlaylistDuplicateAddTest {

    @AfterTest
    fun reset() {
        XtreamRepository.verifyForTest = null
        XtreamRepository.persistWriteForTest = null
        XtreamRepository.clearLocalState()
    }

    private fun form(name: String?) = XtreamFormInput(
        serverUrl = "http://portal.example.test", username = "", password = "", name = name,
        epgUrl = null, dnsProvider = "system", autoRefreshHours = 24,
        sourceType = SOURCE_TYPE_STALKER, macAddress = "00:1A:79:AB:CD:EF",
    )

    private fun saved(): XtreamAccount =
        stalkerAccountFromForm(form("stalker"))!!.copy(categorySelections = CategorySelections(live = listOf("7", "9")))

    private fun install(account: XtreamAccount) {
        XtreamRepository.installAccountsForTest(listOf(account))
        XtreamRepository.persistWriteForTest = { _, _ -> }
        XtreamRepository.verifyForTest = { Result.success(Unit) }
    }

    @Test
    fun `adding a duplicate reports it and changes nothing`() {
        val existing = saved()
        install(existing)
        var reported: XtreamAccount? = null
        var finished = false
        XtreamRepository.addFromFormChecked(form("OnnTest"), onDuplicate = { reported = it }) { finished = true }
        assertEquals(existing, reported)
        assertTrue(!finished, "a duplicate is neither saved nor failed: the person decides")
        assertEquals(listOf(existing), XtreamRepository.uiState.value.accounts, "the stored playlist is untouched")
    }

    @Test
    fun `a new login is added as before`() = runBlocking {
        val existing = saved()
        install(existing)
        val done = CompletableDeferred<Boolean>()
        XtreamRepository.addFromFormChecked(form("x").copy(macAddress = "00:1A:79:00:00:01"), onDuplicate = { error("not a duplicate") }) { done.complete(it) }
        assertTrue(withTimeout(10_000) { done.await() })
        assertEquals(2, XtreamRepository.uiState.value.accounts.size)
    }

    @Test
    fun `update it keeps the name and the content choices`() = runBlocking {
        val existing = saved()
        install(existing)
        val done = CompletableDeferred<Boolean>()
        XtreamRepository.updateDuplicate(existing, form(null).copy(stalkerPassword = "pw")) { done.complete(it) }
        assertTrue(withTimeout(10_000) { done.await() })
        val now = XtreamRepository.uiState.value.accounts.single()
        assertEquals("stalker", now.name, "the saved name survives an empty Name field")
        assertEquals(listOf("7", "9"), now.categorySelections.live, "content choices survive")
        assertEquals("pw", now.stalkerPassword, "fields the form carries are updated")
    }

    @Test
    fun `update it uses the typed name when one was filled in`() = runBlocking {
        val existing = saved()
        install(existing)
        val done = CompletableDeferred<Boolean>()
        XtreamRepository.updateDuplicate(existing, form("OnnTest")) { done.complete(it) }
        assertTrue(withTimeout(10_000) { done.await() })
        assertEquals("OnnTest", XtreamRepository.uiState.value.accounts.single().name)
    }

    @Test
    fun `an M3U file is never a duplicate`() {
        install(saved())
        assertNull(XtreamRepository.duplicateOf(form("f").copy(sourceType = SOURCE_TYPE_M3U_FILE)))
        assertNotNull(XtreamRepository.duplicateOf(form("g")))
    }
}
