package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Which list the guide's search box is showing while text is typed (F5). */
internal enum class GuideSearchTab { CHANNELS, SHOWS }

/**
 * The tab shown while the viewer has not picked one: Channels when a channel name matches (the search box's old
 * behaviour), otherwise Shows. Pure so the phone, desktop and TV pick the same way.
 */
internal fun defaultGuideSearchTab(channelMatches: Int): GuideSearchTab =
    if (channelMatches > 0) GuideSearchTab.CHANNELS else GuideSearchTab.SHOWS

/** What the "Shows in the guide" list shows. [status] is Idle for a query too short to search. */
internal data class GuideShowSearchState(
    val query: String = "",
    val status: LoadStatus = LoadStatus.Idle,
    val groups: List<GuideProgrammeSearchPolicy.Group> = emptyList(),
)

/**
 * F5: runs the guide's programme search for the box's text, so the screen only draws. Debounced (a search per settled
 * query, not per keystroke), the newest query wins, and every search ends — Loaded, Empty or Failed with Retry —
 * through [BoundedLoad] (a store that cannot be read is Failed, never "nothing in the guide").
 */
internal class GuideShowSearchController(
    private val scope: CoroutineScope,
    private val search: suspend (query: String) -> List<GuideProgrammeSearchPolicy.Group>,
    private val debounceMs: Long = DEBOUNCE_MS,
) {
    private val _state = MutableStateFlow(GuideShowSearchState())
    val state: StateFlow<GuideShowSearchState> = _state
    private var job: Job? = null

    fun onQuery(query: String) = start(query, keepShown = false)

    private fun start(query: String, keepShown: Boolean) {
        if (!keepShown && query == _state.value.query) return
        job?.cancel()
        if (GuideProgrammeSearchPolicy.queryTokens(query).isEmpty()) {
            _state.value = GuideShowSearchState(query = query)
            return
        }
        val shown = if (keepShown) _state.value.groups else emptyList()
        _state.value = GuideShowSearchState(query, BoundedLoad.begin(LoadSurface.GUIDE_SEARCH), shown)
        job = scope.launch {
            delay(debounceMs)
            val outcome = BoundedLoad.run(LoadSurface.GUIDE_SEARCH, isEmpty = { it.isEmpty() }) { search(query) }
            _state.value = GuideShowSearchState(query, outcome.status, outcome.valueOrNull().orEmpty())
        }
    }

    /** Search the same query again (the lineup changed, or Retry), keeping what is shown until the answer lands. */
    fun refresh() = start(_state.value.query, keepShown = true)

    fun retry() = refresh()

    companion object {
        const val DEBOUNCE_MS = 300L
    }
}
