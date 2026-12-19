package com.nuvio.app.features.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.nuvio.app.core.auth.findCause
import com.nuvio.app.core.telemetry.api.PlaybackFailureProps
import java.io.IOException
import java.nio.ByteBuffer

/**
 * The VOD source answered with something that is definitely not media ([NotMediaResponsePolicy]): a web page, an
 * API refusal, or an empty answer under an HTML label. Only closed classes are carried, never the body or a host.
 * The loader never retries it ([NotMediaFatalLoadErrorHandlingPolicy]) and the player reports it at once.
 */
class NotMediaResponseException(
    val contentTypeClass: String,
    val bodyClass: String,
) : IOException("The source answered with content_type_class=$contentTypeClass body_class=$bodyClass, not media")

/** The VOD source answered with a page instead of media ([NotMediaResponseException]). */
internal fun PlaybackException.isNotMediaAnswer(): Boolean = findCause<NotMediaResponseException>() != null

/**
 * Ends a VOD open at once when its server answered with a page instead of video (12-18 reports on TV: ~50 s of
 * "buffering before first frame" on `content_type_class=html body_class=empty`). Twin of NuvioTV's guard.
 *
 * Only opens of [requestedUrl] are checked, so sidecar subtitles loading through the same chain never count. A
 * response labelled as media (`video/`, octet-stream, an HLS or MPEG-TS type) is passed through untouched; any other
 * label gets its first [PlaybackResponseLedger.HEAD_BYTES] bytes read ahead, classified, and then served to the
 * reader unchanged. Sits below the VOD disk cache.
 */
@OptIn(UnstableApi::class)
internal class NotMediaGuardDataSource(
    private val upstream: DataSource,
    private val requestedUrl: String,
) : DataSource by upstream, androidx.media3.common.ByteBufferDataReader {

    private var head: ByteArray = EMPTY
    private var headSize = 0
    private var headRead = 0

    override fun supportsByteBufferRead(): Boolean =
        upstream is androidx.media3.common.ByteBufferDataReader && upstream.supportsByteBufferRead()

    override fun open(dataSpec: DataSpec): Long {
        clearHead()
        val length = upstream.open(dataSpec)
        if (dataSpec.uri.toString() != requestedUrl) return length
        val contentType = upstream.responseHeaders.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.firstOrNull()
        val contentTypeClass = PlaybackFailureProps.contentTypeClass(contentType)
        if (contentTypeClass in MEDIA_LABELS) return length

        val limit = if (length == C.LENGTH_UNSET.toLong()) {
            PlaybackResponseLedger.HEAD_BYTES.toInt()
        } else {
            minOf(length, PlaybackResponseLedger.HEAD_BYTES).toInt()
        }
        val peeked = ByteArray(limit)
        var filled = 0
        while (filled < limit) {
            val n = upstream.read(peeked, filled, limit - filled)
            if (n == C.RESULT_END_OF_INPUT) break
            filled += n
        }
        val headBytes = peeked.copyOf(filled)
        val bodyClass = PlaybackFailureProps.bodyClass(headBytes)
        val xmlRoot = if (bodyClass == "xml") NotMediaResponsePolicy.xmlRootOf(headBytes) else null
        if (NotMediaResponsePolicy.isDefinitelyNotMedia(contentTypeClass, bodyClass, xmlRoot)) {
            runCatching { upstream.close() }
            throw NotMediaResponseException(contentTypeClass, bodyClass)
        }
        head = peeked
        headSize = filled
        headRead = 0
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val pending = headSize - headRead
        if (pending > 0) {
            val n = minOf(pending, length)
            System.arraycopy(head, headRead, buffer, offset, n)
            headRead += n
            return n
        }
        return upstream.read(buffer, offset, length)
    }

    override fun read(buffer: ByteBuffer, length: Int): Int {
        if (length == 0) return 0
        val pending = headSize - headRead
        if (pending > 0) {
            val n = minOf(pending, length, buffer.remaining())
            buffer.put(head, headRead, n)
            headRead += n
            return n
        }
        return (upstream as androidx.media3.common.ByteBufferDataReader).read(buffer, length)
    }

    override fun close() {
        clearHead()
        upstream.close()
    }

    private fun clearHead() {
        head = EMPTY
        headSize = 0
        headRead = 0
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val requestedUrl: String,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = NotMediaGuardDataSource(upstream.createDataSource(), requestedUrl)
    }

    private companion object {
        val EMPTY = ByteArray(0)

        /** Labels that already say "media": the bytes are not read ahead, the engine judges them as today. */
        val MEDIA_LABELS = setOf("video", "octet", "hls", "mp2t")
    }
}

/**
 * Media3's default recovery for a re-openable link, except that a page instead of media
 * ([NotMediaResponseException]) fails the load at once: it answers the same way on every request.
 */
@OptIn(UnstableApi::class)
internal object NotMediaFatalLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (loadErrorInfo.exception.findCause<NotMediaResponseException>() != null) C.TIME_UNSET
        else super.getRetryDelayMsFor(loadErrorInfo)
}
