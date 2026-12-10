package com.nuvio.app.features.trackersync.internal

import com.nuvio.app.features.trackersync.api.PhoneLoginFailure
import com.nuvio.app.features.trackersync.api.TrackerKeepStatus
import com.nuvio.app.features.trackersync.api.TrackerKeepView

/**
 * On-screen words, one place (fork UI: English, like the other fork settings sections). Plain and factual (DR-49):
 * a failure says what happened and offers Retry (DR-46). Never says "encrypted" — the server keeps tokens as-is.
 */
internal object TrackerSignInCopy {
    const val SECTION = "Tuvora account"
    const val TITLE = "Keep tracker sign-ins in my Tuvora account"
    const val RETRY = "Retry"

    private const val ON_OFF = "Saves your Trakt and Simkl sign-ins to this profile on Tuvora's servers, so your other " +
        "devices on this profile are signed in too. Off: each device keeps its own."

    fun description(view: TrackerKeepView): String = when {
        !view.accountSignedIn -> "Sign in to your Tuvora account to use this."
        view.status is TrackerKeepStatus.Failed && (view.status as TrackerKeepStatus.Failed).whileSaving ->
            "Couldn't save this setting. Check your connection and retry."
        view.status is TrackerKeepStatus.Failed -> "Couldn't check this setting. Check your connection and retry."
        view.status is TrackerKeepStatus.Loading -> "Checking…"
        else -> ON_OFF
    }

    fun phoneFailure(reason: PhoneLoginFailure): String = when (reason) {
        PhoneLoginFailure.EXPIRED -> "The code expired before the sign-in finished."
        PhoneLoginFailure.NOT_SIGNED_IN -> "Sign in to your Tuvora account on this device first."
        PhoneLoginFailure.TOO_MANY -> "Too many sign-ins are waiting on this account. Wait a few minutes, then retry."
        PhoneLoginFailure.NETWORK -> "Couldn't reach Tuvora. Check your connection and retry."
    }
}
