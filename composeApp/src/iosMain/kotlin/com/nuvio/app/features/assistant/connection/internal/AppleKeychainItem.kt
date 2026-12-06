package com.nuvio.app.features.assistant.connection.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * One generic-password Keychain item (service + account), readable after the first unlock and never migrated to
 * another device (`...AfterFirstUnlockThisDeviceOnly`), the same attributes the house MDBList store uses. Foundation
 * and Security only, so it compiles unchanged into :tvosCore. Failures throw; callers decide what they mean.
 */
@OptIn(ExperimentalForeignApi::class)
internal class AppleKeychainItem(private val service: String, private val account: String) {
    fun read(): String? = query { q ->
        CFDictionarySetValue(q, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(q, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(q, result.ptr)
            if (status == errSecItemNotFound) return@memScoped null
            check(status == errSecSuccess) { "Keychain read failed (OSStatus $status)" }
            val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
            try {
                val bytes = CFDataGetBytePtr(data) ?: return@memScoped null
                ByteArray(CFDataGetLength(data).toInt()) { bytes[it].toByte() }.decodeToString()
            } finally {
                CFRelease(data)
            }
        }
    }

    fun write(value: String) = query { q ->
        val bytes = value.encodeToByteArray().toUByteArray()
        require(bytes.isNotEmpty())
        val data = CFDataCreate(null, bytes.refTo(0), bytes.size.toLong()) ?: error("Keychain value could not be encoded")
        val attributes = dictionary()
        try {
            CFDictionarySetValue(attributes, kSecValueData, data)
            val update = SecItemUpdate(q, attributes)
            if (update == errSecItemNotFound) {
                CFDictionarySetValue(q, kSecValueData, data)
                CFDictionarySetValue(q, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                val added = SecItemAdd(q, null)
                check(added == errSecSuccess) { "Keychain add failed (OSStatus $added)" }
            } else {
                check(update == errSecSuccess) { "Keychain update failed (OSStatus $update)" }
            }
        } finally {
            CFRelease(attributes)
            CFRelease(data)
        }
    }

    fun delete() = query { q ->
        val status = SecItemDelete(q)
        check(status == errSecSuccess || status == errSecItemNotFound) { "Keychain delete failed (OSStatus $status)" }
    }

    private fun dictionary(): CFMutableDictionaryRef =
        CFDictionaryCreateMutable(null, 0L, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            ?: error("Keychain query could not be created")

    private inline fun <T> query(block: (CFMutableDictionaryRef) -> T): T {
        val serviceRef = CFStringCreateWithCString(null, service, kCFStringEncodingUTF8) ?: error("Keychain service could not be encoded")
        val accountRef = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8) ?: run { CFRelease(serviceRef); error("Keychain account could not be encoded") }
        val q = dictionary()
        try {
            CFDictionarySetValue(q, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(q, kSecAttrService, serviceRef)
            CFDictionarySetValue(q, kSecAttrAccount, accountRef)
            return block(q)
        } finally {
            CFRelease(q)
            CFRelease(accountRef)
            CFRelease(serviceRef)
        }
    }
}
