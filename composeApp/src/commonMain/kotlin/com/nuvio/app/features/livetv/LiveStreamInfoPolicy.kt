package com.nuvio.app.features.livetv

/**
 * What upstream's stream-info overlay shows in its Source section for a live channel. A channel has no
 * addon or release name, so the channel is the source and the programme (the replayed one during catch-up,
 * otherwise the one airing now) is the stream line. The media rows come from the engine and hide when unknown.
 */
internal object LiveStreamInfoPolicy {
    data class Header(val sourceName: String, val streamName: String)

    fun header(channelTitle: String, nowProgrammeTitle: String?, catchUpProgrammeTitle: String?): Header {
        val channel = channelTitle.trim()
        val programme = (catchUpProgrammeTitle?.takeIf { it.isNotBlank() } ?: nowProgrammeTitle)?.trim().orEmpty()
        return Header(sourceName = channel, streamName = programme.takeUnless { it.equals(channel, ignoreCase = true) }.orEmpty())
    }
}
