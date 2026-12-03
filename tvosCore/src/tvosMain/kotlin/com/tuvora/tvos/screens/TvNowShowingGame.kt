package com.tuvora.tvos.screens

import com.nuvio.app.features.livetv.GuideNowNextPolicy
import com.nuvio.app.features.livetv.LiveTvData
import com.nuvio.app.features.radar.NowShowingGamePolicy
import com.nuvio.app.features.radar.RadarFixture
import com.nuvio.app.features.radar.RadarRepository
import com.nuvio.app.features.radar.RadarTime
import com.nuvio.app.features.radar.opensGameScreen
import com.tuvora.tvos.player.TvPlayerSession
import kotlinx.coroutines.CancellationException

/**
 * Apple TV's live player Game control (S1b): the Sports fixture the playing channel is confidently showing now, decided by
 * the shared [NowShowingGamePolicy] (the phone's and desktop's rule). The player asks when it opens a channel and when the
 * viewer brings the controls up — never on a timer. Reads the channel's guide through the same cached ladder the guide uses.
 */
object TvNowShowingGame {
    private var askedToLoad = false

    suspend fun fixture(session: TvPlayerSession): RadarFixture? {
        val contentId = session.liveChannelId ?: return null
        if (!askedToLoad) { askedToLoad = true; RadarRepository.ensureLoaded() }
        val nowMs = RadarTime.nowMs()
        val now = try {
            GuideNowNextPolicy.select(LiveTvData.programmes(contentId), nowMs).now
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null   // no guide: the channel-name tier still answers
        }
        val programme = now?.let { NowShowingGamePolicy.Programme(it.title, it.description, it.startMs, it.endMs) }
        val slate = NowShowingGamePolicy.slate(RadarRepository.uiState.value)
        return NowShowingGamePolicy.decide(session.title, programme, slate, nowMs)?.fixture?.takeIf { it.opensGameScreen() }
    }
}
