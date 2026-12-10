package com.nuvio.app.features.tracking

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** UX445 (iPhone sim pass 12-10): a new user saw "Trakt is unavailable … until it reconnects" with no Trakt at all. */
class TrackingSourceNoticePolicyTest {
    @Test
    fun theBuiltInDefaultFallingBackSaysNothing() {
        assertFalse(TrackingSourceNoticePolicy.showFallback(requested = "TRAKT", effective = "LOCAL", default = "TRAKT"))
    }

    @Test
    fun aSourceTheUserChoseThatIsDisconnectedIsExplained() {
        assertTrue(TrackingSourceNoticePolicy.showFallback(requested = "SIMKL", effective = "LOCAL", default = "TRAKT"))
    }

    @Test
    fun aSourceInUseNeedsNoNotice() {
        assertFalse(TrackingSourceNoticePolicy.showFallback(requested = "SIMKL", effective = "SIMKL", default = "TRAKT"))
    }
}
