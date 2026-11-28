package dev.emil.hikari.core.data.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.dataWithBytes
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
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
import platform.darwin.OSStatus
import platform.posix.memcpy

/**
 * iOS counterpart of the Android Keystore store: generic-password items in the Keychain,
 * `AfterFirstUnlockThisDeviceOnly` (never in backups, never migrated to another device), no
 * access group and no iCloud sync. A read error behaves like a lost Android key: the item is
 * dropped and `null` returned, so the user simply signs in again.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class KeychainSecretStore(private val service: String = "dev.emil.hikari.secrets") : SecretStore {
    private val mutex = Mutex()

    override suspend fun read(name: String): ByteArray? = mutex.withLock {
        withContext(Dispatchers.IO) {
            memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = withQuery(name, kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne) { q ->
                    SecItemCopyMatching(q, result.ptr)
                }
                when (status) {
                    errSecSuccess -> (CFBridgingRelease(result.value) as? NSData)?.toByteArray()
                    errSecItemNotFound -> null
                    else -> {
                        withQuery(name) { q -> SecItemDelete(q) }
                        null
                    }
                }
            }
        }
    }

    override suspend fun write(name: String, value: ByteArray) = mutex.withLock {
        withContext(Dispatchers.IO) {
            withQuery(name) { q -> SecItemDelete(q) }
            val data = CFBridgingRetain(value.toNSData())
            try {
                val status = withQuery(
                    name,
                    kSecValueData to data,
                    kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                ) { q -> SecItemAdd(q, null) }
                check(status == errSecSuccess) { "keychain write failed ($status)" }
            } finally {
                CFBridgingRelease(data)
            }
        }
    }

    override suspend fun delete(name: String) = mutex.withLock {
        withContext(Dispatchers.IO) { withQuery(name) { q -> SecItemDelete(q) }; Unit }
    }

    /** Builds `class + service + account (+ extras)` as a CFDictionary for one Keychain call. */
    private inline fun withQuery(
        account: String,
        vararg extra: Pair<CFStringRef?, CFTypeRef?>,
        call: (CFDictionaryRef?) -> OSStatus,
    ): OSStatus {
        val dict = CFDictionaryCreateMutable(null, (3 + extra.size).convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        val serviceRef = CFBridgingRetain(service)
        val accountRef = CFBridgingRetain(sanitize(account))
        try {
            CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(dict, kSecAttrService, serviceRef)
            CFDictionaryAddValue(dict, kSecAttrAccount, accountRef)
            extra.forEach { (k, v) -> CFDictionaryAddValue(dict, k, v) }
            return call(dict)
        } finally {
            CFBridgingRelease(serviceRef)
            CFBridgingRelease(accountRef)
            CFRelease(dict)
        }
    }

    private fun sanitize(name: String) = name.filter { it.isLetterOrDigit() || it in "-_." }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    return ByteArray(size).apply { usePinned { memcpy(it.addressOf(0), bytes, length) } }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.dataWithBytes(it.addressOf(0), size.convert()) }
