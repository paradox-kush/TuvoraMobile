package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

class LiveStreamInfoPolicyTest {
    @Test
    fun `live channel shows the programme airing now under the channel`() {
        assertEquals(
            LiveStreamInfoPolicy.Header("BBC One", "News at Six"),
            LiveStreamInfoPolicy.header("BBC One", nowProgrammeTitle = "News at Six", catchUpProgrammeTitle = null),
        )
    }

    @Test
    fun `catch-up shows the replayed programme not the one airing now`() {
        assertEquals(
            LiveStreamInfoPolicy.Header("BBC One", "Match of the Day"),
            LiveStreamInfoPolicy.header("BBC One", nowProgrammeTitle = "News at Six", catchUpProgrammeTitle = "Match of the Day"),
        )
    }

    @Test
    fun `no guide data leaves only the channel`() {
        assertEquals(
            LiveStreamInfoPolicy.Header("BBC One", ""),
            LiveStreamInfoPolicy.header(" BBC One ", nowProgrammeTitle = null, catchUpProgrammeTitle = " "),
        )
    }

    @Test
    fun `a programme named like its channel is not repeated`() {
        assertEquals(
            LiveStreamInfoPolicy.Header("Sky News", ""),
            LiveStreamInfoPolicy.header("Sky News", nowProgrammeTitle = "sky news", catchUpProgrammeTitle = null),
        )
    }
}
