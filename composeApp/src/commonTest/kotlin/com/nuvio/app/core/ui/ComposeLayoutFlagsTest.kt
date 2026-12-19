package com.nuvio.app.core.ui

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import kotlin.test.Test
import kotlin.test.assertFalse

/**
 * Sentry TUVORA-ANDROID-PHONE-A (12-19, Galaxy Z Fold, 1.29.4): "measure() may not be called multiple times on the
 * same Measurable" from LazyGrid's cache-window keepAroundItems — the default every LazyVerticalGrid took on with
 * Compose 1.13 (12-02). The app turns that default off at start, so grids use the prefetch they shipped with before.
 */
@OptIn(ExperimentalFoundationApi::class)
class ComposeLayoutFlagsTest {
    @Test
    fun gridsDoNotTakeTheDefaultCacheWindow() {
        ComposeLayoutFlags.apply()
        assertFalse(ComposeFoundationFlags.isPreferDefaultCacheWindowOverPrefetchStrategyLazyGrid)
    }
}
