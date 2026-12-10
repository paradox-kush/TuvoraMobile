package com.nuvio.app.core.ui.nav

import com.nuvio.app.core.ui.AskPresenterPolicy
import com.nuvio.app.core.ui.NavItem
import com.nuvio.app.core.ui.NavItem.Ask
import com.nuvio.app.core.ui.NavItem.Home
import com.nuvio.app.core.ui.NavItem.Iptv
import com.nuvio.app.core.ui.NavItem.Library
import com.nuvio.app.core.ui.NavItem.Profile
import com.nuvio.app.core.ui.NavItem.Search
import com.nuvio.app.core.ui.NavItem.Sports
import com.nuvio.app.core.ui.NavSurface
import com.nuvio.app.core.ui.PhoneNavPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** DR-56 (OPTION_B_ASK_IN_SEARCH_DESIGN.md §7): every row of the table, then the invariants over all inputs. */
class PhoneNavPolicyTest {

    private val phoneSurfaces = listOf(NavSurface.PhoneNativeBar, NavSurface.PhoneComposeBar)
    private val flags = listOf(true, false)

    @Test
    fun `iPhone system bar is Home Search Library IPTV Sports whether or not Ask is offered`() {
        for (ask in flags) assertEquals(listOf(Home, Search, Library, Iptv, Sports), PhoneNavPolicy.bar(ask, NavSurface.PhoneNativeBar), "ask=$ask")
    }

    @Test
    fun `Compose phone bar is the system bar plus Profile whether or not Ask is offered`() {
        for (ask in flags) assertEquals(listOf(Home, Search, Library, Iptv, Sports, Profile), PhoneNavPolicy.bar(ask, NavSurface.PhoneComposeBar), "ask=$ask")
    }

    @Test
    fun `tablet pill with Ask has Ask after Library`() {
        assertEquals(listOf(Home, Search, Library, Ask, Iptv, Sports, Profile), PhoneNavPolicy.bar(true, NavSurface.TabletPill))
    }

    @Test
    fun `tablet pill without Ask drops only Ask`() {
        assertEquals(listOf(Home, Search, Library, Iptv, Sports, Profile), PhoneNavPolicy.bar(false, NavSurface.TabletPill))
    }

    @Test
    fun `a phone bar never contains Ask`() {
        for (surface in phoneSurfaces) for (ask in flags) assertFalse(Ask in PhoneNavPolicy.bar(ask, surface), "$surface ask=$ask")
    }

    @Test
    fun `Library is in every bar`() {
        for (surface in NavSurface.entries) for (ask in flags) assertTrue(Library in PhoneNavPolicy.bar(ask, surface), "$surface ask=$ask")
    }

    @Test
    fun `a phone bar is identical whether Ask is offered or not`() {
        for (surface in phoneSurfaces) assertEquals(PhoneNavPolicy.bar(false, surface), PhoneNavPolicy.bar(true, surface), "$surface")
    }

    @Test
    fun `the iPhone system bar is exactly five`() {
        for (ask in flags) assertEquals(5, PhoneNavPolicy.bar(ask, NavSurface.PhoneNativeBar).size, "ask=$ask")
    }

    @Test
    fun `the pill contains Ask exactly when Ask is offered`() {
        for (ask in flags) assertEquals(ask, Ask in PhoneNavPolicy.bar(ask, NavSurface.TabletPill), "ask=$ask")
    }

    @Test
    fun `every bar follows the canonical order so the Compose bars can draw it by filtering`() {
        for (surface in NavSurface.entries) for (ask in flags) {
            val bar = PhoneNavPolicy.bar(ask, surface)
            assertEquals(PhoneNavPolicy.CANONICAL_ORDER.filter { it in bar }, bar, "$surface ask=$ask")
            assertEquals(bar.distinct(), bar, "$surface ask=$ask: no item twice")
        }
    }

    @Test
    fun `the native bar is published as comma-separated names Swift can parse`() {
        assertEquals("Home,Search,Library,Iptv,Sports", PhoneNavPolicy.encodeBar(PhoneNavPolicy.bar(true, NavSurface.PhoneNativeBar)))
    }

    // ---------------------------------------------------------------- AskPresenterPolicy (§5, F6)

    private class Route(val name: String) { override fun toString() = name }

    /** One iPhone host: a stack root (route null) or a pushed page (its route object). */
    private data class Host(val stack: String, val route: Any?)

    private val pushedA = Route("integrations")
    private val pushedB = Route("details")
    private val roots = listOf("Home", "Search", "Library", "Iptv", "Sports", "Settings")

    // Pushed hosts are made by ScreenViewController, which does not know its stack: they all say "Home".
    private val hosts = roots.map { Host(it, null) } + Host("Home", pushedA) + Host("Home", pushedB)

    private val fronts: List<Pair<String?, Any?>> =
        listOf<Pair<String?, Any?>>(null to null) + roots.map { it to null } + roots.flatMap { listOf(it to pushedA, it to pushedB) }

    private fun renderers(front: Pair<String?, Any?>, native: Boolean = true) =
        hosts.filter { AskPresenterPolicy.renders(it.stack, it.route, front.first, front.second, native) }

    @Test
    fun `exactly one native host renders Ask for every front host`() {
        for (front in fronts) assertEquals(1, renderers(front).size, "front=$front: ${renderers(front)}")
    }

    @Test
    fun `the Settings root renders when the Settings cover is up and the tab under it does not`() {
        assertEquals(listOf(Host("Settings", null)), renderers("Settings" to null))
    }

    @Test
    fun `a page pushed on the Settings cover renders and the Settings root under it does not`() {
        assertEquals(listOf(Host("Home", pushedA)), renderers("Settings" to pushedA))
    }

    @Test
    fun `a pushed page is matched by identity and not by an equal route`() {
        val twin = Route("integrations")
        assertFalse(AskPresenterPolicy.renders("Home", twin, "Settings", pushedA, usesNativeNavigation = true))
        assertTrue(AskPresenterPolicy.renders("Home", pushedA, "Settings", pushedA, usesNativeNavigation = true))
    }

    @Test
    fun `the Library cover root renders while it is frontmost`() {
        assertEquals(listOf(Host("Library", null)), renderers("Library" to null))
    }

    @Test
    fun `before Swift reports a front host only Home renders`() {
        assertEquals(listOf(Host("Home", null)), renderers(null to null))
    }

    @Test
    fun `a Compose-only shell has one host and it always renders`() {
        for (front in fronts) {
            assertTrue(AskPresenterPolicy.renders("Home", null, front.first, front.second, usesNativeNavigation = false), "front=$front")
        }
    }

    @Test
    fun `NavItem has no entry the policy forgets`() {
        val drawn = NavSurface.entries.flatMap { s -> flags.flatMap { PhoneNavPolicy.bar(it, s) } }.toSet()
        assertEquals(NavItem.entries.toSet(), drawn)
    }
}
