package com.nuvio.app.features.assistant.connection.internal

import com.nuvio.app.features.assistant.connection.api.ChatGptCredential
import com.nuvio.app.features.assistant.connection.api.ChatGptCredentialStore
import com.nuvio.app.features.assistant.connection.api.SecureStorageUnavailableException
import com.nuvio.app.features.assistant.connection.api.SiwcInstallRecord
import com.nuvio.app.features.assistant.connection.api.SiwcInstallStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * The ChatGPT session in the iOS Keychain (`AfterFirstUnlockThisDeviceOnly`: not in backups, not on another device).
 * A record that cannot be decoded reads as signed out and is removed; a Keychain that refuses the write throws
 * [SecureStorageUnavailableException] (never a plaintext fallback).
 */
internal class IosChatGptCredentialStore(
    private val item: AppleKeychainItem = AppleKeychainItem(SERVICE, "chatgpt-session"),
) : ChatGptCredentialStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()

    override suspend fun load(): ChatGptCredential? = lock.withLock {
        val text = runCatching { item.read() }.getOrNull() ?: return@withLock null
        runCatching { json.decodeFromString(ChatGptCredential.serializer(), text) }.getOrElse {
            runCatching { item.delete() }
            null
        }
    }

    override suspend fun save(credential: ChatGptCredential) = lock.withLock {
        try {
            item.write(json.encodeToString(ChatGptCredential.serializer(), credential))
        } catch (_: Exception) {
            throw SecureStorageUnavailableException("the Keychain refused the assistant session")
        }
    }

    override suspend fun clear() = lock.withLock { runCatching { item.delete() }; Unit }

    companion object {
        const val SERVICE = "com.nuvio.media.assistant"
    }
}

/** The non-secret install record, kept next to the credential so both have the same lifetime. */
internal class IosSiwcInstallStore(
    private val item: AppleKeychainItem = AppleKeychainItem(IosChatGptCredentialStore.SERVICE, "install"),
) : SiwcInstallStore {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun read(): SiwcInstallRecord? =
        runCatching { item.read() }.getOrNull()?.let { runCatching { json.decodeFromString(SiwcInstallRecord.serializer(), it) }.getOrNull() }

    override suspend fun write(record: SiwcInstallRecord) {
        item.write(json.encodeToString(SiwcInstallRecord.serializer(), record))
    }
}
