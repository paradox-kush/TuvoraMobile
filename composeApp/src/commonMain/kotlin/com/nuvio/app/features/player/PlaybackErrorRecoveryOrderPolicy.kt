package com.nuvio.app.features.player

/**
 * Which recovery runs first when a stream fails. The player's error chain is: refresh an expiring link, next Usenet
 * release, next source, then the other engine. For an IPTV source the link refresh always claims the error and, for an
 * Xtream source, gets the identical URL back and ends the chain with the error, so the engine switch was unreachable.
 *
 * A format failure (the bytes arrived but this engine cannot read them: "unrecognized file format", a decoder error)
 * is what the other engine can fix and a fresh link cannot, so on an IPTV source it goes first. Nothing is lost: if
 * the other engine fails too, that failure runs the chain again and the link refresh still gets its turn (the engine
 * switch fires at most once per source). Add-on and debrid sources keep upstream's order: an expired debrid link often
 * serves an HTML page that reads as "unsupported", which the refresh or the next source does fix.
 */
internal object PlaybackErrorRecoveryOrderPolicy {
    fun engineBeforeLinkRefresh(category: String, isIptvSource: Boolean): Boolean =
        isIptvSource && (category == PlaybackFailureCategoryPolicy.UNSUPPORTED || category == PlaybackFailureCategoryPolicy.DECODER)
}
