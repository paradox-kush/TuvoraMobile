package com.nuvio.app.features.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.contracts.AskEducationEvent
import com.nuvio.app.core.contracts.AskEducationPolicy
import com.nuvio.app.core.contracts.AskEducationState
import com.nuvio.app.core.contracts.AskEntry
import com.nuvio.app.core.contracts.AskSurfaceAccess
import com.nuvio.app.core.contracts.EducationAction
import com.nuvio.app.core.contracts.EducationSurface
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.nuvio
import kotlinx.coroutines.flow.MutableStateFlow

private val NOT_OFFERED = MutableStateFlow(false)
private val NOTHING_TOLD = MutableStateFlow(AskEducationState())

/** What Search draws for Ask, and what each press does. Plain values and lambdas: the row names no assistant type. */
class SearchAskRowModel internal constructor(
    internal val state: SearchAskRowState,
    internal val onOpen: () -> Unit,
    internal val onExample: (String) -> Unit,
    internal val onDismissExamples: () -> Unit,
)

/**
 * The Ask row's model for [query], or null while Ask is not offered (S8: nothing is composed, no gap). Reaches Ask only
 * through the `AskSurfaceAccess` port. Also keeps the example chips' education: a visit that showed them counts when
 * Search stops being the active screen (or leaves composition), never on a timer.
 */
@Composable
fun rememberSearchAskRow(query: String): SearchAskRowModel? {
    val host = AskSurfaceAccess.current()
    val offered by (host?.inNavigation ?: NOT_OFFERED).collectAsStateWithLifecycle()
    val connected by (host?.connected ?: NOT_OFFERED).collectAsStateWithLifecycle()
    val education by (host?.education ?: NOTHING_TOLD).collectAsStateWithLifecycle()
    val active = LocalScreenActive.current

    val examples = AskEducationPolicy.showExamples(education, offered)
    val state = SearchAskPolicy.row(offered, connected, query, examples)
    val showingExamples = state is SearchAskRowState.Idle && state.examples && active

    // [0]: this visit showed the chips and has not been counted yet.
    val visitShown = remember { BooleanArray(1) }
    LaunchedEffect(showingExamples) {
        if (showingExamples && !visitShown[0] && host != null) {
            visitShown[0] = true
            host.reportEducation(EducationSurface.SearchExamples, EducationAction.Shown, education.examplesVisits + 1)
        }
    }
    LaunchedEffect(active) {
        if (!active && visitShown[0] && host != null) {
            visitShown[0] = false
            host.educationEvent(AskEducationEvent.SearchVisitEnded)
        }
    }
    DisposableEffect(host) {
        onDispose {
            if (visitShown[0] && host != null) {
                visitShown[0] = false
                host.educationEvent(AskEducationEvent.SearchVisitEnded)
            }
        }
    }

    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    if (host == null || state is SearchAskRowState.Hidden) return null
    // The search field may still hold the keyboard. On iOS, presenting the native Ask sheet while a Compose text
    // session is live makes UIKit unmark the text mid-present, which re-enters Compose layout and aborts the app
    // ("performMeasureAndLayout called during measure layout"). So drop focus first and present on a later frame.
    val openAfterKeyboard: (() -> Unit) -> Unit = { open ->
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        scope.launch {
            withFrameNanos { }
            withFrameNanos { }
            open()
        }
    }
    return SearchAskRowModel(
        state = state,
        onOpen = {
            openAfterKeyboard {
                when (state) {
                    is SearchAskRowState.Query -> host.open(state.text, AskEntry.SearchRowQuery, state.kind)
                    else -> host.open(null, AskEntry.SearchRowIdle)
                }
            }
        },
        onExample = { text -> openAfterKeyboard { host.open(text, AskEntry.SearchExample) } },
        onDismissExamples = {
            visitShown[0] = false
            host.educationEvent(AskEducationEvent.ExamplesDismissed)
        },
    )
}

/**
 * DR-56 §3: Ask's one entry on phones and tablets, in the Search list under the field. A neutral card (gold is for
 * forward buttons only). A tap opens Ask with the query in the box and never sends it. Thin: the words and the
 * states are `SearchAskPolicy`.
 */
@Composable
fun SearchAskRow(model: SearchAskRowModel, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    val state = model.state
    val title: String
    val subline: String?
    val isIdle: Boolean
    when (state) {
        is SearchAskRowState.Idle -> { title = SearchAskPolicy.TITLE_IDLE; subline = state.subline; isIdle = true }
        is SearchAskRowState.Query -> { title = SearchAskPolicy.title(state.text); subline = state.subline; isIdle = false }
        SearchAskRowState.Hidden -> return
    }
    val examples = state as? SearchAskRowState.Idle
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
    ) {
        Surface(
            onClick = model.onOpen,
            modifier = Modifier.fillMaxWidth(),
            color = tokens.colors.surface,
            contentColor = tokens.colors.textPrimary,
            shape = tokens.shapes.card,
            border = BorderStroke(tokens.borders.hairline, tokens.colors.borderSubtle),
        ) {
            Row(
                Modifier.padding(horizontal = tokens.spacing.cardPadding, vertical = tokens.spacing.controlGap),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
            ) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = tokens.colors.textSecondary, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isIdle && examples?.examples == true) NewTag()
                    }
                    if (subline != null) {
                        Text(
                            subline,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (isIdle && examples?.examples == true) {
                    NuvioIconActionButton(Icons.Filled.Close, SearchAskPolicy.CLOSE_EXAMPLES, onClick = model.onDismissExamples)
                }
            }
        }
        if (isIdle && examples?.examples == true) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
                for (example in SearchAskPolicy.EXAMPLES) {
                    Chip(label = example, selected = false, onClick = { model.onExample(example) })
                }
            }
        }
    }
}

@Composable
private fun NewTag() {
    val tokens = MaterialTheme.nuvio
    Surface(
        color = tokens.colors.overlaySelected,
        contentColor = tokens.colors.textPrimary,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            SearchAskPolicy.TAG_NEW,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
