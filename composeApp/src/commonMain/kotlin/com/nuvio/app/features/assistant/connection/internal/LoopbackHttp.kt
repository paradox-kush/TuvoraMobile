package com.nuvio.app.features.assistant.connection.internal

/**
 * The tiny HTTP the sign-in redirect needs (`GET /auth/callback?...`), as pure functions, so Android's `ServerSocket`
 * and iOS's `NWListener` (Swift) answer the browser the same way. Only the request line matters; the first valid
 * callback wins; any other path (a browser's favicon request) gets 404 and the listener keeps waiting.
 */
internal object LoopbackHttp {
    /** Shown in the browser tab once the redirect arrived. The link opens the app (`tuvora://home`) on a tap. */
    const val PAGE = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">" +
        "<title>Tuvora</title><p style=\"font-family:sans-serif;font-size:18px;margin:24px\">" +
        "You can close this tab and return to Tuvora.</p>" +
        "<p style=\"font-family:sans-serif;font-size:18px;margin:24px\"><a href=\"tuvora://home\">Open Tuvora</a></p>"

    sealed interface Decision {
        data class Callback(val query: Map<String, String>) : Decision
        data object NotFound : Decision
    }

    fun decide(requestLine: String, path: String = Siwc.CALLBACK_PATH): Decision {
        val parts = requestLine.trim().split(' ')
        val target = parts.getOrNull(1).orEmpty()
        if (parts.getOrNull(0) != "GET" || target.substringBefore('?') != path) return Decision.NotFound
        return Decision.Callback(parseQuery(target.substringAfter('?', "")))
    }

    fun responseBytes(decision: Decision): ByteArray = when (decision) {
        is Decision.NotFound -> "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".encodeToByteArray()
        is Decision.Callback -> {
            val body = PAGE.encodeToByteArray()
            ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").encodeToByteArray() + body
        }
    }

    /** First value wins per key, like probe.py's `parse_qs(...)[0]`; `+` is a space; malformed escapes stay literal. */
    fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val k = percentDecode(pair.substringBefore('='))
            val v = percentDecode(pair.substringAfter('=', ""))
            if (k !in out) out[k] = v
        }
        return out
    }

    fun percentDecode(text: String): String {
        val bytes = ArrayList<Byte>(text.length)
        var i = 0
        val raw = text.encodeToByteArray()
        while (i < raw.size) {
            val b = raw[i].toInt()
            if (b == '+'.code) { bytes.add(' '.code.toByte()); i++ }
            else if (b == '%'.code && i + 2 < raw.size && hex(raw[i + 1].toInt()) >= 0 && hex(raw[i + 2].toInt()) >= 0) {
                bytes.add(((hex(raw[i + 1].toInt()) shl 4) or hex(raw[i + 2].toInt())).toByte()); i += 3
            } else { bytes.add(raw[i]); i++ }
        }
        return bytes.toByteArray().decodeToString()
    }

    private fun hex(c: Int): Int = when (c.toChar()) {
        in '0'..'9' -> c - '0'.code
        in 'a'..'f' -> c - 'a'.code + 10
        in 'A'..'F' -> c - 'A'.code + 10
        else -> -1
    }
}
