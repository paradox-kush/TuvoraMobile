package com.nuvio.app.features.assistant.connection.api

import com.nuvio.app.features.common.lifecycle.Disposable

/*
 * The OS-touching half of the ChatGPT connection, as ports. Shared code (sign-in policy, refresh, the Responses
 * client) depends only on these; each platform feeds them with its own mechanism (Desktop: `desktopMain`).
 * No `expect`/`actual` on purpose: the same shared files compile unchanged into NuvioMobile and :tvosCore.
 */

/** Where the session's tokens live: the OS secure store, never plaintext. Implementations never log values. */
interface ChatGptCredentialStore {
    suspend fun load(): ChatGptCredential?

    /** Throws [SecureStorageUnavailableException] when no secure store can hold it; never falls back silently. */
    suspend fun save(credential: ChatGptCredential)

    suspend fun clear()
}

class SecureStorageUnavailableException(message: String) : Exception(message)

/** The non-secret install record (host id + issued client id). */
interface SiwcInstallStore {
    suspend fun read(): SiwcInstallRecord?
    suspend fun write(record: SiwcInstallRecord)
}

/** Cryptographic primitives the platform provides (a CSPRNG and SHA-256). */
interface AuthCrypto {
    fun secureRandomBytes(size: Int): ByteArray
    fun sha256(data: ByteArray): ByteArray
}

/** RS256 check of an ID token against one JWKS key (modulus and exponent, unsigned big-endian bytes). */
fun interface JwsSignatureVerifier {
    fun verifyRs256(signingInput: ByteArray, signature: ByteArray, modulus: ByteArray, exponent: ByteArray): Boolean
}

/** Opens the authorize URL in the user's own browser (never an embedded web view). False when nothing opened. */
fun interface BrowserLauncher {
    fun open(url: String): Boolean
}

/** Binds the loopback redirect listener (`127.0.0.1:1455`) BEFORE the browser opens. */
fun interface LoopbackListener {
    /** A bound listener, or a failure (port taken, no permission). */
    fun bind(): Result<LoopbackCallback>
}

/** A bound listener; [dispose] closes the socket (also on cancel). */
interface LoopbackCallback : Disposable {
    /** Suspends until a `GET /auth/callback` arrives and returns its query parameters. Cancellable. */
    suspend fun await(): Map<String, String>

    /**
     * Returns once it is safe for the browser to take the foreground. Android: the sign-in keep-alive service has
     * gone foreground (a process an OEM freezes the moment it is backgrounded never gets there, and Android then
     * kills the app: TUVORA-ANDROID-PHONE-2). The flow bounds this wait and opens the browser regardless.
     */
    suspend fun ready() {}
}

/**
 * Moves a credential record to another device ("Connect a TV", OpenAI's self-hosted-VM procedure). The transport
 * (pairing code + relay, local network, …) is not decided yet; this is the seam it plugs into.
 */
interface HandoverTransport {
    /** True only once the receiver has confirmed it holds the record. */
    suspend fun send(record: ChatGptHandoverRecord): Boolean
}
