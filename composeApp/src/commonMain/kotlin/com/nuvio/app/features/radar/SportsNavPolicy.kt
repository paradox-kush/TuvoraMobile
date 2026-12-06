package com.nuvio.app.features.radar

/** Where the Sports tab currently is. Booleans, not objects, so the decision tests without the UI. */
internal data class SportsNavState(
    val browsing: Boolean = false,
    val browseCategoryOpen: Boolean = false,
    val leaguePageOpen: Boolean = false,
    val fixturesPageOpen: Boolean = false,
    val gameOpen: Boolean = false,
) {
    val atRoot: Boolean get() = !browsing && !browseCategoryOpen && !leaguePageOpen && !fixturesPageOpen && !gameOpen
}

/**
 * Navigation decisions of the phone Sports tab (UX ledger 5): re-selecting the tab always lands on the Sports root,
 * and Back goes one level and never reaches the Exit-app dialog while a sub-page is open.
 */
internal object SportsNavPolicy {
    val root = SportsNavState()

    /** The user taps the Sports tab while already on it: back to the root, whatever page is open. */
    fun onReselect(state: SportsNavState): SportsNavState = root

    /**
     * Back inside the tab. Null = already at the root, so Back is not ours (the shell decides).
     * One level at a time (DR-38): a fixtures or league page closes and reveals whatever opened it (the
     * browse list, the category, or the overview); the browse drill-down then steps back the same way.
     */
    fun onBack(state: SportsNavState): SportsNavState? = when {
        state.atRoot -> null
        state.gameOpen -> state.copy(gameOpen = false)
        state.fixturesPageOpen -> state.copy(fixturesPageOpen = false)
        state.leaguePageOpen -> state.copy(leaguePageOpen = false)
        state.browseCategoryOpen -> state.copy(browseCategoryOpen = false)
        else -> root
    }
}
