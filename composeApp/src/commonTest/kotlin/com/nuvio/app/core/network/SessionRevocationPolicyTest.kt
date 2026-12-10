package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionRevocationPolicyTest {
    @Test
    fun `the backend's marked 401 is a revocation`() {
        assertTrue(SessionRevocationPolicy.isRevoked(401, "revoked"))
        assertTrue(SessionRevocationPolicy.isRevoked(401, " Revoked "))
    }

    @Test
    fun `a bare 401 or another status is never a revocation`() {
        // An expired JWT or an edge refusal must keep the session (recover-not-eject).
        assertFalse(SessionRevocationPolicy.isRevoked(401, null))
        assertFalse(SessionRevocationPolicy.isRevoked(401, "other"))
        assertFalse(SessionRevocationPolicy.isRevoked(403, "revoked"))
        assertFalse(SessionRevocationPolicy.isRevoked(200, "revoked"))
    }

    @Test
    fun `the revocation message is one the existing invalid-session classifier already matches`() {
        // nuvio-backend check_request() message; AuthRepository.isInvalidRefreshError looks for "invalid session".
        val body = "invalid session: this device was signed out from another device"
        assertTrue(com.nuvio.app.core.auth.AuthRepository.isInvalidRefreshError(401, body.lowercase()))
    }
}
