package com.tuvora.tvos.screens

import com.nuvio.app.features.profilecopy.api.ProfileCopyFailure
import com.nuvio.app.features.profilecopy.api.ProfileCopyRequest
import com.nuvio.app.features.profilecopy.api.ProfileCopyResult
import com.nuvio.app.features.profilecopy.api.ProfileSettingsCopier
import com.nuvio.app.features.profiles.NuvioProfile
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvProfileCopyTest {
    private val profiles = listOf(
        NuvioProfile(profileIndex = 3, name = "Guest"),
        NuvioProfile(profileIndex = 1, name = "Dad"),
        NuvioProfile(profileIndex = 2, name = "Kid"),
    )

    @AfterTest
    fun reset() {
        TvProfileCopy.copierOverride = null
    }

    @Test
    fun `copy settings is offered after Edit only with another profile and a copier`() {
        val p = TvProfileManagePolicy
        assertEquals(
            listOf(TvProfileOption.Edit, TvProfileOption.CopySettings, TvProfileOption.SetPin, TvProfileOption.Delete),
            p.options(2, pinEnabled = false, profileCount = 3, canCopy = true),
        )
        assertFalse(TvProfileOption.CopySettings in p.options(1, pinEnabled = false, profileCount = 1, canCopy = true))
        assertFalse(TvProfileOption.CopySettings in p.options(2, pinEnabled = false, profileCount = 3, canCopy = false))
        assertEquals("Copy Settings", p.optionTitle(TvProfileOption.CopySettings))
        assertNull(p.pinModeFor(TvProfileOption.CopySettings, pinEnabled = true))
    }

    @Test
    fun `sources leave out the target and start on the primary`() {
        assertEquals(listOf(1, 2), TvProfileCopy.sources(3, profiles).map { it.profileId })
        assertEquals(1, TvProfileCopy.defaultSourceIndex(3, profiles))
        assertEquals(2, TvProfileCopy.defaultSourceIndex(1, profiles))
        assertEquals("Dad (Primary)", TvProfileCopy.sourceLabel("Dad", isPrimary = true))
    }

    @Test
    fun `a landed copy returns no message and passes the request through`() = runTest {
        var seen: ProfileCopyRequest? = null
        TvProfileCopy.copierOverride = ProfileSettingsCopier { seen = it; ProfileCopyResult.Copied }
        assertTrue(TvProfileCopy.isAvailable())
        assertNull(TvProfileCopy.runProfileCopy(sourceIndex = 1, targetIndex = 3, copyApiKeys = true))
        assertEquals(ProfileCopyRequest(1, 3, true), seen)
    }

    @Test
    fun `a failure comes back as a plain message for Retry`() = runTest {
        TvProfileCopy.copierOverride = ProfileSettingsCopier { ProfileCopyResult.Failed(ProfileCopyFailure.SourceHasNoSettings) }
        assertEquals(TvProfileCopy.message(ProfileCopyFailure.SourceHasNoSettings), TvProfileCopy.runProfileCopy(1, 3, false))
    }

    @Test
    fun `a copy that never answers ends with the timeout message`() = runTest {
        TvProfileCopy.copierOverride = ProfileSettingsCopier { awaitCancellation() }
        assertEquals(TvProfileCopy.message(ProfileCopyFailure.TimedOut), TvProfileCopy.runProfileCopy(1, 3, false, deadlineMs = 1_000))
    }
}
