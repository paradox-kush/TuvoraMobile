package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Sim pass 12-09 F-4: Ask's "Sign in to Tuvora" dead-ended for a Continue Without Account guest. */
class GuestSignInPolicyTest {
    private val guest = AuthState.Authenticated(userId = "g", email = null, isAnonymous = true)
    private val member = AuthState.Authenticated(userId = "m", email = "a@b.c", isAnonymous = false)

    @Test
    fun aGuestIsOfferedSignInAndItsRequestOpensTheSignInScreen() {
        assertTrue(GuestSignInPolicy.accountOffersSignIn(guest))
        assertTrue(GuestSignInPolicy.requestOpensSignIn(guest))
    }

    @Test
    fun aSignedOutViewerIsOfferedSignInButHasNoGuestToResume() {
        assertTrue(GuestSignInPolicy.accountOffersSignIn(AuthState.Unauthenticated))
        assertTrue(GuestSignInPolicy.requestOpensSignIn(AuthState.Unauthenticated))
        assertFalse(GuestSignInPolicy.canResumeGuest(AuthState.Unauthenticated))
    }

    @Test
    fun aSignedInMemberIsNeverSentToSignIn() {
        assertFalse(GuestSignInPolicy.accountOffersSignIn(member))
        assertFalse(GuestSignInPolicy.requestOpensSignIn(member))
        assertFalse(GuestSignInPolicy.canResumeGuest(member))
    }

    @Test
    fun backingOutOfSignInResumesTheSameGuestNotANewOne() {
        assertTrue(GuestSignInPolicy.canResumeGuest(guest))
    }

    @Test
    fun whileAuthIsLoadingNothingIsOffered() {
        assertFalse(GuestSignInPolicy.accountOffersSignIn(AuthState.Loading))
        assertFalse(GuestSignInPolicy.canResumeGuest(AuthState.Loading))
    }

    // UX446 (iPhone sim pass 12-10): a guest saw Sign Out and a red Delete Account. A guest's data is local only;
    // Sign Out then Continue Without Account mints a NEW guest id and strands that data, and there is no account to
    // delete. Only a real account gets them.
    @Test
    fun aGuestIsNotOfferedSignOutOrDeleteAccount() {
        assertFalse(GuestSignInPolicy.accountOffersSignOut(guest))
        assertFalse(GuestSignInPolicy.accountOffersDelete(guest, deletionEnabled = true))
    }

    @Test
    fun aMemberIsOfferedSignOutAndDeleteWhenDeletionIsEnabled() {
        assertTrue(GuestSignInPolicy.accountOffersSignOut(member))
        assertTrue(GuestSignInPolicy.accountOffersDelete(member, deletionEnabled = true))
        assertFalse(GuestSignInPolicy.accountOffersDelete(member, deletionEnabled = false))
    }

    @Test
    fun signedOutOrLoadingIsOfferedNeitherSignOutNorDelete() {
        for (state in listOf(AuthState.Unauthenticated, AuthState.Loading)) {
            assertFalse(GuestSignInPolicy.accountOffersSignOut(state))
            assertFalse(GuestSignInPolicy.accountOffersDelete(state, deletionEnabled = true))
        }
    }
}
