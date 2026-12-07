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
import com.nuvio.app.core.ui.PhoneNavLayout
import com.nuvio.app.core.ui.PhoneNavPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** DR-55 (ASK_CENTRE_TAB_DESIGN.md §6): every row of the table, then the invariants over all inputs. */
class PhoneNavPolicyTest {

    private val phoneSurfaces = listOf(NavSurface.PhoneNativeBar, NavSurface.PhoneComposeBar)
    private val flags = listOf(true, false)

    @Test
    fun `iPhone system bar with Ask puts Ask in slot 3 and Library in the corner`() {
        assertEquals(PhoneNavLayout(listOf(Home, Search, Ask, Iptv, Sports), cornerLibrary = true), PhoneNavPolicy.layout(true, NavSurface.PhoneNativeBar))
    }

    @Test
    fun `iPhone system bar without Ask keeps Library in slot 3 and no corner button`() {
        assertEquals(PhoneNavLayout(listOf(Home, Search, Library, Iptv, Sports), cornerLibrary = false), PhoneNavPolicy.layout(false, NavSurface.PhoneNativeBar))
    }

    @Test
    fun `Compose phone bar with Ask keeps Profile last`() {
        assertEquals(
            PhoneNavLayout(listOf(Home, Search, Ask, Iptv, Sports, Profile), cornerLibrary = true),
            PhoneNavPolicy.layout(true, NavSurface.PhoneComposeBar),
        )
    }

    @Test
    fun `Compose phone bar without Ask is todays bar`() {
        assertEquals(
            PhoneNavLayout(listOf(Home, Search, Library, Iptv, Sports, Profile), cornerLibrary = false),
            PhoneNavPolicy.layout(false, NavSurface.PhoneComposeBar),
        )
    }

    @Test
    fun `tablet pill with Ask keeps Library and puts Ask at the centre of seven`() {
        val layout = PhoneNavPolicy.layout(true, NavSurface.TabletPill)
        assertEquals(PhoneNavLayout(listOf(Home, Search, Library, Ask, Iptv, Sports, Profile), cornerLibrary = false), layout)
        assertEquals(3, layout.bar.indexOf(Ask), "slot 4 of 7 is the literal centre")
    }

    @Test
    fun `tablet pill without Ask drops only Ask`() {
        assertEquals(
            PhoneNavLayout(listOf(Home, Search, Library, Iptv, Sports, Profile), cornerLibrary = false),
            PhoneNavPolicy.layout(false, NavSurface.TabletPill),
        )
    }

    @Test
    fun `a phone bar never holds both Ask and Library`() {
        for (surface in phoneSurfaces) for (ask in flags) {
            val bar = PhoneNavPolicy.layout(ask, surface).bar
            assertFalse(Ask in bar && Library in bar, "$surface ask=$ask: $bar")
        }
    }

    @Test
    fun `on a phone Library is reachable exactly once - bar xor corner`() {
        for (surface in phoneSurfaces) for (ask in flags) {
            val layout = PhoneNavPolicy.layout(ask, surface)
            assertTrue((Library in layout.bar) xor layout.cornerLibrary, "$surface ask=$ask: $layout")
            assertEquals(Library in layout.bar, PhoneNavPolicy.libraryInBar(ask, surface), "$surface ask=$ask")
        }
    }

    @Test
    fun `the tablet never draws the corner button and always has Library in the pill`() {
        for (ask in flags) {
            assertFalse(PhoneNavPolicy.layout(ask, NavSurface.TabletPill).cornerLibrary, "ask=$ask")
            assertTrue(PhoneNavPolicy.libraryInBar(ask, NavSurface.TabletPill), "ask=$ask")
        }
    }

    @Test
    fun `nothing but slot 3 moves when Ask comes and goes`() {
        for (surface in phoneSurfaces) {
            val withAsk = PhoneNavPolicy.layout(true, surface).bar
            val without = PhoneNavPolicy.layout(false, surface).bar
            assertEquals(withAsk.size, without.size, "$surface")
            assertEquals(Ask, withAsk[2], "$surface: slot 3 is Ask")
            assertEquals(Library, without[2], "$surface: slot 3 is Library")
            assertEquals(withAsk.filterIndexed { i, _ -> i != 2 }, without.filterIndexed { i, _ -> i != 2 }, "$surface")
        }
    }

    @Test
    fun `the iPhone system bar is never longer than five`() {
        for (ask in flags) assertTrue(PhoneNavPolicy.layout(ask, NavSurface.PhoneNativeBar).bar.size <= 5, "ask=$ask")
    }

    @Test
    fun `Ask is never in a layout when it is not offered`() {
        for (surface in NavSurface.entries) {
            val layout = PhoneNavPolicy.layout(false, surface)
            assertFalse(Ask in layout.bar, "$surface")
            assertFalse(layout.cornerLibrary, "$surface")
        }
    }

    @Test
    fun `every bar follows the canonical order so the Compose bars can draw it by filtering`() {
        for (surface in NavSurface.entries) for (ask in flags) {
            val bar = PhoneNavPolicy.layout(ask, surface).bar
            assertEquals(PhoneNavPolicy.CANONICAL_ORDER.filter { it in bar }, bar, "$surface ask=$ask")
            assertEquals(bar.distinct(), bar, "$surface ask=$ask: no item twice")
        }
    }

    @Test
    fun `the native bar is published as comma-separated names Swift can parse`() {
        assertEquals("Home,Search,Ask,Iptv,Sports", PhoneNavPolicy.encodeBar(PhoneNavPolicy.layout(true, NavSurface.PhoneNativeBar).bar))
        assertEquals("Home,Search,Library,Iptv,Sports", PhoneNavPolicy.encodeBar(PhoneNavPolicy.layout(false, NavSurface.PhoneNativeBar).bar))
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
        val drawn = NavSurface.entries.flatMap { s -> flags.flatMap { PhoneNavPolicy.layout(it, s).bar } }.toSet()
        assertEquals(NavItem.entries.toSet(), drawn)
    }
}
