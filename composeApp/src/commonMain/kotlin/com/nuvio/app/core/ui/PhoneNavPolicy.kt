package com.nuvio.app.core.ui

/**
 * The surface a phone or tablet draws its main navigation on (DR-56, research/assistant-ux/OPTION_B_ASK_IN_SEARCH_DESIGN.md §2).
 *  - [PhoneNativeBar]: the iPhone system tab bar (iOS 26+), five items, Profile is the corner avatar.
 *  - [PhoneComposeBar]: the Compose floating or classic bottom bar (Android phone, iPhone before iOS 26).
 *  - [TabletPill]: the Compose top pill on tablets and iPad (768 dp and wider).
 */
enum class NavSurface { PhoneNativeBar, PhoneComposeBar, TabletPill }

/** One item of the main navigation. Declared in the only order any bar may draw them ([PhoneNavPolicy.CANONICAL_ORDER]). */
enum class NavItem { Home, Search, Library, Ask, Iptv, Sports, Profile }

/**
 * DR-56: on a phone the bar is places only (Home, Search, Library, IPTV, Sports, plus Profile where Compose draws it)
 * for every profile, always; Ask is a row inside Search there. Tablets and iPad have room, so their pill also holds
 * Ask after Library while Ask is offered. The Compose bars and the iPhone SwiftUI bar only draw what this returns
 * (Swift reads it through [encodeBar], never re-implements it). Pure.
 *
 * [askInNavigation] is "Ask is offered here and not hidden on this device" (`AskSurfaceHost.inNavigation`): false on
 * a kids profile, on a self-hosted backend, before a profile is chosen, and when the Assistant switch is off.
 */
object PhoneNavPolicy {
    /** Every bar is a subsequence of this, so a bar built by filtering it in this order is always right. */
    val CANONICAL_ORDER: List<NavItem> = NavItem.entries

    fun bar(askInNavigation: Boolean, surface: NavSurface): List<NavItem> = when (surface) {
        NavSurface.PhoneNativeBar -> PHONE_PLACES
        NavSurface.PhoneComposeBar -> PHONE_PLACES + NavItem.Profile
        NavSurface.TabletPill -> CANONICAL_ORDER.filter { it != NavItem.Ask || askInNavigation }
    }

    /** The bar as Swift reads it from `NuvioNativeTabBarItems`: item names joined by commas, e.g. "Home,Search,Library,Iptv,Sports". */
    fun encodeBar(bar: List<NavItem>): String = bar.joinToString(",") { it.name }

    private val PHONE_PLACES: List<NavItem> = listOf(NavItem.Home, NavItem.Search, NavItem.Library, NavItem.Iptv, NavItem.Sports)
}

/**
 * DR-55 §5 (F6): "one presenter, the frontmost host". On the iPhone shell every tab root, the Settings and Library
 * covers, and every pushed page is its own Compose host, and each could present the Ask sheet from its own view
 * controller; a host under the Settings cover (or under the pushed Integrations page) presented it out of sight. So
 * exactly one host draws Ask: the one Swift reports in front through `nativeFrontHostChanged`, which names the
 * frontmost stack ("Settings" / "Library" while that cover is up, else the selected tab) and its top pushed route
 * (null at the stack's root). Before Swift reports anything the front is Home's root, the tab it selects first.
 *
 * A host is identified the same way: a tab or cover root by its stack name ([hostRoute] null; names are
 * `AppScreenTab` names, which Swift's `NuvioAppTab` raw values match); a pushed page by the very route object it was
 * created for (compared by identity: Swift hands back the instance it pushed). A Compose-only shell (Android, the
 * in-app preview) has one host, which always draws. Pure.
 */
object AskPresenterPolicy {
    const val DEFAULT_FRONT_HOST = "Home"

    fun renders(
        hostStack: String,
        hostRoute: Any?,
        frontStack: String?,
        frontRoute: Any?,
        usesNativeNavigation: Boolean,
    ): Boolean {
        if (!usesNativeNavigation) return true
        if (frontRoute != null) return hostRoute != null && hostRoute === frontRoute
        return hostRoute == null && hostStack.equals(frontStack ?: DEFAULT_FRONT_HOST, ignoreCase = true)
    }
}
