package com.nuvio.app.core.ui

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi

/**
 * Compose behaviour switches the app sets once, before any screen composes (first line of [com.nuvio.app.App]).
 *
 * LazyGrid cache window: Compose 1.13 (this app since 12-02) made every LazyVerticalGrid keep a default cache window
 * and measure the rows around the viewport after each pass (keepAroundItems). On a Galaxy Z Fold that pass measured an
 * already-measured item and crashed with "measure() may not be called multiple times on the same Measurable"
 * (Sentry TUVORA-ANDROID-PHONE-A). Google ships this flag as the kill switch for that default (b/543758449); off, grids
 * use the LazyGridPrefetchStrategy they had on Compose 1.11. Revisit when a Compose release fixes keepAroundItems.
 */
@OptIn(ExperimentalFoundationApi::class)
object ComposeLayoutFlags {
    fun apply() {
        ComposeFoundationFlags.isPreferDefaultCacheWindowOverPrefetchStrategyLazyGrid = false
    }
}
