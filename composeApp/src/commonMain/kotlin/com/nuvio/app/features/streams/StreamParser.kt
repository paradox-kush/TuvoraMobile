package com.nuvio.app.features.streams

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

object StreamParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** The playable entries of an add-on's stream answer, plus what a placeholder entry said (F38). */
    data class ParsedStreams(
        val streams: List<StreamItem>,
        /** Text of the first placeholder entry (nothing to play, open, resolve or download), if any. */
        val placeholderNote: String? = null,
    )

    fun parse(
        payload: String,
        addonName: String,
        addonId: String,
        addonLogo: String? = null,
    ): List<StreamItem> = parseWithPlaceholders(payload, addonName, addonId, addonLogo).streams

    /** Builds the lane for one add-on answer: its playable streams, and its own "no links" note when it had none. */
    fun parseGroup(
        payload: String,
        addonName: String,
        addonId: String,
        addonLogo: String? = null,
    ): AddonStreamGroup {
        val parsed = parseWithPlaceholders(payload, addonName, addonId, addonLogo)
        return AddonStreamGroup(
            addonName = addonName,
            addonId = addonId,
            streams = parsed.streams,
            isLoading = false,
            noLinkNote = parsed.placeholderNote.takeIf { parsed.streams.isEmpty() },
        )
    }

    fun parseWithPlaceholders(
        payload: String,
        addonName: String,
        addonId: String,
        addonLogo: String? = null,
    ): ParsedStreams {
        val root = json.parseToJsonElement(payload).jsonObject
        val streamsArray = root["streams"] as? JsonArray ?: return ParsedStreams(emptyList())
        var placeholderNote: String? = null
        val streams = streamsArray.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val url = obj.string("url")
            val infoHash = obj.string("infoHash")
            val externalUrl = obj.string("externalUrl")
            val ytId = obj.string("ytId")?.trim()?.takeIf { it.isNotEmpty() }
            val clientResolve = obj.objectValue("clientResolve")?.toClientResolve()
            val nzbUrl = obj.string("nzbUrl")?.trim()?.takeIf { it.isNotEmpty() }

            // Must have at least one source or external target; otherwise it is a placeholder (F38).
            if (NoLinkSourcePolicy.isPlaceholder(url, infoHash, externalUrl, ytId, clientResolve != null, nzbUrl)) {
                if (placeholderNote == null) {
                    placeholderNote = NoLinkSourcePolicy.noteOf(
                        name = obj.string("name"),
                        title = obj.string("title"),
                        description = obj.string("description"),
                    )
                }
                return@mapNotNull null
            }

            val hintsObj = obj["behaviorHints"] as? JsonObject
            val proxyHeaders = hintsObj
                ?.objectValue("proxyHeaders")
                ?.toProxyHeaders()
            StreamItem(
                name = obj.string("name"),
                title = obj.string("title"),
                description = obj.string("description") ?: obj.string("title"),
                url = url,
                infoHash = infoHash,
                fileIdx = obj.int("fileIdx"),
                externalUrl = externalUrl,
                ytId = ytId,
                sources = obj.stringList("sources"),
                addonName = addonName,
                addonId = addonId,
                addonLogo = addonLogo,
                streamType = normalizeStreamType(obj.string("type")),
                clientResolve = clientResolve,
                externalSubtitles = obj.subtitles(),
                nzbUrl = nzbUrl,
                nzbServers = obj.stringList("servers"),
                fileMustInclude = obj.string("fileMustInclude"),
                behaviorHints = StreamBehaviorHints(
                    bingeGroup = hintsObj?.string("bingeGroup"),
                    notWebReady = (hintsObj?.boolean("notWebReady") ?: false) || proxyHeaders != null,
                    videoHash = hintsObj?.string("videoHash"),
                    videoSize = hintsObj?.long("videoSize"),
                    filename = hintsObj?.string("filename"),
                    proxyHeaders = proxyHeaders,
                    clearKeys = hintsObj?.get("clearKeys").toStreamClearKeys(),
                ),
            )
        }
        return ParsedStreams(streams = streams, placeholderNote = placeholderNote)
    }

    private fun JsonObject.subtitles(): List<StreamSubtitle> =
        (this["subtitles"] as? JsonArray)?.mapNotNull { element ->
            val subtitle = element as? JsonObject ?: return@mapNotNull null
            val url = subtitle.subtitleText("url") ?: return@mapNotNull null
            StreamSubtitle(
                url = url,
                language = subtitle.subtitleText("lang") ?: subtitle.subtitleText("language") ?: "und",
                name = subtitle.subtitleText("label") ?: subtitle.subtitleText("name"),
            )
        }.orEmpty()

    private fun JsonObject.subtitleText(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }
            ?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

    private fun JsonObject.string(name: String): String? =
        this[name]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.int(name: String): Int? =
        this[name]?.jsonPrimitive?.let { primitive ->
            primitive.intOrNull ?: primitive.contentOrNull?.toIntOrNull()
        }

    private fun JsonObject.long(name: String): Long? =
        this[name]?.jsonPrimitive?.let { primitive ->
            primitive.longOrNull ?: primitive.contentOrNull?.toLongOrNull()
        }

    private fun JsonObject.boolean(name: String): Boolean? =
        this[name]?.jsonPrimitive?.booleanOrNull

    private fun JsonObject.objectValue(name: String): JsonObject? =
        this[name] as? JsonObject

    private fun JsonObject.stringList(name: String): List<String> =
        (this[name] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf(String::isNotBlank) }
            .orEmpty()

    private fun JsonObject.intList(name: String): List<Int> =
        (this[name] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.intOrNull }
            .orEmpty()

    private fun JsonObject.stringMap(): Map<String, String> =
        entries.mapNotNull { (key, value) ->
            (value as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.let { key to it }
        }.toMap()

    private fun JsonObject.toProxyHeaders(): StreamProxyHeaders? {
        val requestHeaders = objectValue("request")?.stringMap().orEmpty().takeIf { it.isNotEmpty() }
        val responseHeaders = objectValue("response")?.stringMap().orEmpty().takeIf { it.isNotEmpty() }
        if (requestHeaders == null && responseHeaders == null) {
            return null
        }
        return StreamProxyHeaders(
            request = requestHeaders,
            response = responseHeaders,
        )
    }

    private fun JsonObject.toClientResolve(): StreamClientResolve =
        StreamClientResolve(
            type = string("type"),
            infoHash = string("infoHash"),
            fileIdx = int("fileIdx"),
            magnetUri = string("magnetUri"),
            sources = stringList("sources"),
            torrentName = string("torrentName"),
            filename = string("filename"),
            mediaType = string("mediaType"),
            mediaId = string("mediaId"),
            mediaOnlyId = string("mediaOnlyId"),
            title = string("title"),
            season = int("season"),
            episode = int("episode"),
            service = string("service"),
            serviceIndex = int("serviceIndex"),
            serviceExtension = string("serviceExtension"),
            isCached = boolean("isCached"),
            stream = objectValue("stream")?.toClientResolveStream(),
        )

    private fun JsonObject.toClientResolveStream(): StreamClientResolveStream =
        StreamClientResolveStream(
            raw = objectValue("raw")?.toClientResolveRaw(),
        )

    private fun JsonObject.toClientResolveRaw(): StreamClientResolveRaw =
        StreamClientResolveRaw(
            torrentName = string("torrentName"),
            filename = string("filename"),
            size = long("size"),
            folderSize = long("folderSize"),
            tracker = string("tracker"),
            indexer = string("indexer"),
            network = string("network"),
            parsed = objectValue("parsed")?.toClientResolveParsed(),
        )

    private fun JsonObject.toClientResolveParsed(): StreamClientResolveParsed =
        StreamClientResolveParsed(
            rawTitle = string("raw_title"),
            parsedTitle = string("parsed_title"),
            year = int("year"),
            resolution = string("resolution"),
            seasons = intList("seasons"),
            episodes = intList("episodes"),
            quality = string("quality"),
            hdr = stringList("hdr"),
            codec = string("codec"),
            audio = stringList("audio"),
            channels = stringList("channels"),
            languages = stringList("languages"),
            group = string("group"),
            network = string("network"),
            edition = string("edition"),
            duration = long("duration"),
            bitDepth = string("bit_depth"),
            extended = boolean("extended"),
            theatrical = boolean("theatrical"),
            remastered = boolean("remastered"),
            unrated = boolean("unrated"),
        )
}
