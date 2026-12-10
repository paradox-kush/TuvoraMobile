package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.XtreamProgram
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * DS lane M1: a channel's stored past used to be read with `getOrDefault(emptyList())` (M3U) and the catch-up table's
 * soft window (Xtream), so Record series' [readStoredGuide] never saw a failure and saved a rule over an unreadable
 * guide as if it had no airings. The read behind [LiveTvData.historyProgrammesOrThrow] must let the failure through.
 */
class GuideHistoryReadTest {

    @Test
    fun `an unreadable M3U guide is Failed and never an empty past`() = runTest {
        val read = readStoredGuide {
            GuideHistoryRead.read(
                source = GuideHistorySource.Source.STORED_XMLTV,
                storedXmltv = { throw IllegalStateException("database locked") },
                catchUpTable = { error("an M3U channel reads its XMLTV store") },
            )
        }

        assertEquals(StoredGuideRead.Failed, read, "a failed store read must not be rendered as 'no airings'")
    }

    @Test
    fun `an unreadable catch-up table is Failed too`() = runTest {
        val read = readStoredGuide {
            GuideHistoryRead.read(
                source = GuideHistorySource.Source.CATCHUP_TABLE,
                storedXmltv = { error("an Xtream channel reads its catch-up table") },
                catchUpTable = { throw IllegalStateException("database locked") },
            )
        }

        assertEquals(StoredGuideRead.Failed, read)
    }

    @Test
    fun `a readable store with no rows is an empty Ok`() = runTest {
        val read = readStoredGuide {
            GuideHistoryRead.read(GuideHistorySource.Source.STORED_XMLTV, storedXmltv = { emptyList<XtreamProgram>() }, catchUpTable = { emptyList() })
        }

        assertEquals(StoredGuideRead.Ok(emptyList()), read)
    }
}
