package com.nuvio.app.features.assistant.connection.internal

import com.nuvio.app.features.assistant.api.ApplePairingCryptoBridge
import com.nuvio.app.features.assistant.connection.api.AuthCrypto
import com.nuvio.app.features.assistant.connection.api.BrowserLauncher
import com.nuvio.app.features.assistant.connection.api.JwsSignatureVerifier
import com.nuvio.app.features.assistant.connection.api.LoopbackCallback
import com.nuvio.app.features.assistant.connection.api.LoopbackListener
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256_DIGEST_LENGTH
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.coroutines.CompletableDeferred
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecKeyCreateWithData
import platform.Security.SecKeyVerifySignature
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPublic
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeRSA
import platform.Security.kSecKeyAlgorithmRSASignatureMessagePKCS1v15SHA256
import platform.Security.kSecRandomDefault

/** CSPRNG from `SecRandomCopyBytes`, SHA-256 from CommonCrypto (the same cinterop the Simkl PKCE code uses). */
@OptIn(ExperimentalForeignApi::class)
internal object IosAuthCrypto : AuthCrypto {
    override fun secureRandomBytes(size: Int): ByteArray {
        require(size > 0)
        val bytes = ByteArray(size)
        check(SecRandomCopyBytes(kSecRandomDefault, size.toULong(), bytes.refTo(0)) == errSecSuccess) { "Secure random generation failed" }
        return bytes
    }

    override fun sha256(data: ByteArray): ByteArray {
        val output = UByteArray(CC_SHA256_DIGEST_LENGTH.toInt())
        if (data.isEmpty()) {
            CC_SHA256(null, 0u, output.refTo(0))
        } else {
            CC_SHA256(data.refTo(0), data.size.toUInt(), output.refTo(0))
        }
        return ByteArray(output.size) { output[it].toByte() }
    }
}

/**
 * RS256 with Security.framework: the JWKS numbers become a PKCS#1 DER key ([RsaPublicKeyDer]), `SecKeyCreateWithData`
 * restores it and `SecKeyVerifySignature` checks `rsaSignatureMessagePKCS1v15SHA256` over the signing input (iOS and
 * tvOS 10+, developer.apple.com/documentation/security). Any failure is "not verified".
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosJwsVerifier : JwsSignatureVerifier {
    override fun verifyRs256(signingInput: ByteArray, signature: ByteArray, modulus: ByteArray, exponent: ByteArray): Boolean {
        if (signingInput.isEmpty() || signature.isEmpty()) return false
        val der = RsaPublicKeyDer.encode(modulus, exponent).toUByteArray()
        val signed = signingInput.toUByteArray()
        val sig = signature.toUByteArray()
        val derData = CFDataCreate(null, der.refTo(0), der.size.toLong()) ?: return false
        val signedData = CFDataCreate(null, signed.refTo(0), signed.size.toLong())
        val sigData = CFDataCreate(null, sig.refTo(0), sig.size.toLong())
        val attrs = CFDictionaryCreateMutable(null, 0L, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        try {
            if (signedData == null || sigData == null || attrs == null) return false
            CFDictionarySetValue(attrs, kSecAttrKeyType, kSecAttrKeyTypeRSA)
            CFDictionarySetValue(attrs, kSecAttrKeyClass, kSecAttrKeyClassPublic)
            return memScoped {
                val error = alloc<CFErrorRefVar>()
                val key = SecKeyCreateWithData(derData, attrs, error.ptr) ?: return@memScoped false
                try {
                    SecKeyVerifySignature(key, kSecKeyAlgorithmRSASignatureMessagePKCS1v15SHA256, signedData, sigData, error.ptr)
                } finally {
                    CFRelease(key)
                }
            }
        } finally {
            CFRelease(derData)
            signedData?.let { CFRelease(it) }
            sigData?.let { CFRelease(it) }
            attrs?.let { CFRelease(it) }
        }
    }
}

/**
 * What Swift gives the shared sign-in (Kotlin/Native cannot reach SafariServices or Network.framework cleanly, and
 * neither exists in every Apple target, so the doors are Swift, registered once at launch; see `AppleAssistantBridge`).
 */
interface AppleBrowserSession {
    /** Presents [url] in an in-app `SFSafariViewController`. False when nothing could be presented. */
    fun open(url: String): Boolean

    /** Dismisses it (also when it is not showing). */
    fun close()
}

/** A loopback HTTP listener written with `NWListener`; the shared code decides what the browser is answered. */
interface AppleLoopbackServer {
    /**
     * Binds 127.0.0.1:[port] and returns true only once it is listening (false when the port is taken). Each request
     * head (the text up to the blank line) goes to [onRequest]; its return is written back verbatim and the
     * connection closed (the answer is plain ASCII, see `LoopbackHttp`). No other work happens on the Swift side.
     */
    fun start(port: Int, onRequest: (String) -> String): Boolean

    fun stop()
}

object AppleAssistantBridge {
    private var browser: AppleBrowserSession? = null
    private var loopback: AppleLoopbackServer? = null
    private var crypto: ApplePairingCryptoBridge? = null

    /** Swift registers its three doors at launch, before any sign-in or pairing can start. */
    fun register(browser: AppleBrowserSession, loopback: AppleLoopbackServer, crypto: ApplePairingCryptoBridge) {
        this.browser = browser
        this.loopback = loopback
        this.crypto = crypto
    }

    internal fun browser(): AppleBrowserSession? = browser
    internal fun loopback(): AppleLoopbackServer? = loopback
    internal fun crypto(): ApplePairingCryptoBridge? = crypto
}

internal class IosBrowserLauncher(private val session: () -> AppleBrowserSession? = AppleAssistantBridge::browser) : BrowserLauncher {
    override fun open(url: String): Boolean = url.startsWith("https://") && (session()?.open(url) ?: false)
}

/**
 * The loopback listener over the Swift `NWListener`. Binds BEFORE the browser opens (the shared flow's order). Closing
 * it also dismisses the in-app browser, so the person lands back on the app the moment the redirect arrived.
 */
internal class IosLoopbackListener(
    private val server: () -> AppleLoopbackServer? = AppleAssistantBridge::loopback,
    private val browser: () -> AppleBrowserSession? = AppleAssistantBridge::browser,
    private val port: Int = Siwc.PORT,
    private val path: String = Siwc.CALLBACK_PATH,
) : LoopbackListener {
    override fun bind(): Result<LoopbackCallback> = runCatching {
        val listener = server() ?: error("no loopback listener registered")
        val result = CompletableDeferred<Map<String, String>>()
        val bound = listener.start(port) { head ->
            val decision = LoopbackHttp.decide(head.lineSequence().firstOrNull().orEmpty(), path)
            if (decision is LoopbackHttp.Decision.Callback) result.complete(decision.query)
            LoopbackHttp.responseBytes(decision).decodeToString()
        }
        check(bound) { "port in use" }
        object : LoopbackCallback {
            override suspend fun await(): Map<String, String> = result.await()
            override fun dispose() {
                listener.stop()
                result.cancel()
                browser()?.close()
            }
        }
    }
}
