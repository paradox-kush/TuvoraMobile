package com.tuvora.tvos.screens

import com.nuvio.app.core.contracts.TrackerKind
import com.nuvio.app.features.trackersync.api.PhoneLoginState
import com.nuvio.app.features.trackersync.api.TrackerKeepStatus
import com.nuvio.app.features.trackersync.api.TrackerKeepView
import com.nuvio.app.features.trackersync.api.TrackerSignInSyncFeature
import com.nuvio.app.features.trackersync.internal.TrackerSignInCopy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Settings > Tracking "Keep tracker sign-ins in my Tuvora account", flattened for SwiftUI. */
data class TvKeepSignInsRow(
    val title: String,
    val subtitle: String,
    val isOn: Boolean,
    /** The switch takes a press only when the setting is known and nothing is saving. */
    val enabled: Boolean,
    /** A read or save failed: show a Retry row under the switch (DR-46). */
    val showRetry: Boolean,
)

/** "Sign in from your phone", flattened for SwiftUI. [phase]: idle, starting, waiting, signedIn, failed. */
data class TvPhoneSignIn(
    val phase: String,
    val code: String? = null,
    /** The approve page with the code, for the QR. Holds no token. */
    val url: String? = null,
    val shortUrl: String? = null,
    val deadlineEpochMs: Long = 0L,
    /** The failure, said plainly; null unless [phase] is failed. */
    val message: String? = null,
)

/**
 * Apple TV facade over the shared tracker sign-in feature (commonMain features/trackersync), which TvAppGraph installs
 * through registerLogicFeatureContributions. Words come from the shared TrackerSignInCopy (one source of truth with
 * phone and Desktop). The phone wait runs only while the sheet is open: the sheet calls [cancelPhone] when it closes.
 */
object TvTrackerSignIns {
    const val RETRY = TrackerSignInCopy.RETRY
    const val SECTION = TrackerSignInCopy.SECTION

    val keep: Flow<TvKeepSignInsRow>
        get() = TrackerSignInSyncFeature.settings?.view?.map(::row) ?: flowOf(row(TrackerKeepView()))

    /** Settings opened (or Retry): read the setting for the active profile. */
    fun refreshKeep() {
        TrackerSignInSyncFeature.settings?.refresh()
    }

    fun setKeep(enabled: Boolean) {
        TrackerSignInSyncFeature.settings?.setEnabled(enabled)
    }

    val phone: Flow<TvPhoneSignIn>
        get() = TrackerSignInSyncFeature.phoneLogin?.state?.map(::phoneRow) ?: flowOf(TvPhoneSignIn(phase = "idle"))

    fun startPhone(trakt: Boolean) {
        TrackerSignInSyncFeature.phoneLogin?.start(if (trakt) TrackerKind.TRAKT else TrackerKind.SIMKL)
    }

    fun cancelPhone() {
        TrackerSignInSyncFeature.phoneLogin?.cancel()
    }

    /** True when this build has the feature (it is installed at app start); the option is hidden otherwise. */
    fun available(): Boolean = TrackerSignInSyncFeature.phoneLogin != null

    fun phoneInstruction(trakt: Boolean): String =
        "On your phone, scan the code or open the address below, sign in to Tuvora, then sign in to " +
            (if (trakt) "Trakt" else "Simkl") + "."

    internal fun row(view: TrackerKeepView): TvKeepSignInsRow {
        val status = view.status
        return TvKeepSignInsRow(
            title = TrackerSignInCopy.TITLE,
            subtitle = TrackerSignInCopy.description(view),
            isOn = (status as? TrackerKeepStatus.Ready)?.enabled == true,
            enabled = view.accountSignedIn && status is TrackerKeepStatus.Ready && !view.saving,
            showRetry = view.accountSignedIn && status is TrackerKeepStatus.Failed,
        )
    }

    internal fun phoneRow(state: PhoneLoginState): TvPhoneSignIn = when (state) {
        PhoneLoginState.Idle -> TvPhoneSignIn(phase = "idle")
        is PhoneLoginState.Starting -> TvPhoneSignIn(phase = "starting")
        is PhoneLoginState.Waiting -> TvPhoneSignIn(
            phase = "waiting",
            code = state.code,
            url = state.url,
            shortUrl = state.shortUrl,
            deadlineEpochMs = state.deadlineEpochMs,
        )
        is PhoneLoginState.SignedIn -> TvPhoneSignIn(phase = "signedIn")
        is PhoneLoginState.Failed -> TvPhoneSignIn(phase = "failed", message = TrackerSignInCopy.phoneFailure(state.reason))
    }
}
