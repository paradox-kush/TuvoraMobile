package com.nuvio.app.features.search

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.contracts.QueryKind
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Sim pass 12-09 F-1: on the Android phone the Search Ask row did not show in the accessibility tree (no text, no
 * content-desc), so TalkBack and the QA lab could not find it. It must be ONE clickable node that reads its title.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SearchAskRowSemanticsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theQueryRowIsOneClickableNodeReadingItsTitle() {
        var opened = 0
        val model = SearchAskRowModel(
            state = SearchAskRowState.Query("dune part two", QueryKind.TitleLike),
            onOpen = { opened++ },
            onExample = {},
            onDismissExamples = {},
        )
        compose.setContent { NuvioTheme { SearchAskRow(model) } }

        val node = compose.onNode(hasText("Ask about \"dune part two\"") and hasClickAction(), useUnmergedTree = false)
        node.assertExists()
        node.performClick()
        assertEquals(1, opened)
    }
}
