package com.nuvio.app.features.trakt

import com.nuvio.app.core.contracts.TrackerSignIn

/** Tuvora (fork file): Trakt's stored auth <-> the neutral sign-in the "keep tracker sign-ins" feature moves. */
internal fun TraktAuthState.toTrackerSignIn(): TrackerSignIn? {
    if (!isAuthenticated) return null
    return TrackerSignIn(
        accessToken = accessToken!!,
        refreshToken = refreshToken,
        issuedAtEpochSec = createdAt,
        expiresInSec = expiresIn?.toLong(),
        userId = userSlug,
        username = username,
    )
}

/** A sign-in restored from the account. Trakt needs a refresh token; without one there is nothing to install. */
internal fun TrackerSignIn.toTraktAuthState(): TraktAuthState? {
    if (refreshToken.isNullOrBlank()) return null
    return TraktAuthState(
        accessToken = accessToken,
        refreshToken = refreshToken,
        tokenType = "bearer",
        createdAt = issuedAtEpochSec,
        expiresIn = expiresInSec?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
        username = username,
        userSlug = userId,
    )
}
