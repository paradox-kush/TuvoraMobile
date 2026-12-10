package com.nuvio.app.core.auth

/**
 * F-4 (sim pass 12-09): a "Continue Without Account" guest is [AuthState.Authenticated] with `isAnonymous`, so the
 * Account page offered only Sign Out and the app ignored a sign-in request: Ask's "Sign in to Tuvora" dead-ended.
 * Signing out first and choosing Continue Without Account again mints a NEW guest id, leaving the old guest's local
 * data behind. So a guest signs in from inside the app, and backing out resumes the SAME guest. Pure: the Account
 * page and the gate ask it.
 */
object GuestSignInPolicy {
    /** Whether the Account page offers Sign In: signed out, or a guest. */
    fun accountOffersSignIn(state: AuthState): Boolean =
        state is AuthState.Unauthenticated || (state as? AuthState.Authenticated)?.isAnonymous == true

    /** Whether a sign-in request opens the sign-in screen: anyone without a real account. */
    fun requestOpensSignIn(state: AuthState): Boolean =
        state !is AuthState.Authenticated || state.isAnonymous

    /**
     * Whether the sign-in screen, opened from inside the app, may return to the current session instead of creating
     * one: only for a guest (Continue Without Account and Back resume it; no new guest id).
     */
    fun canResumeGuest(state: AuthState): Boolean = (state as? AuthState.Authenticated)?.isAnonymous == true

    /**
     * Whether the Account page offers Sign Out: only a real account (UX446, 12-10). A guest's data is local only, and
     * signing a guest out then continuing again mints a new guest id that strands it.
     */
    fun accountOffersSignOut(state: AuthState): Boolean = (state as? AuthState.Authenticated)?.isAnonymous == false

    /** Whether the Account page offers Delete Account: a real account, when the build allows deletion (UX446). */
    fun accountOffersDelete(state: AuthState, deletionEnabled: Boolean): Boolean =
        deletionEnabled && accountOffersSignOut(state)
}
