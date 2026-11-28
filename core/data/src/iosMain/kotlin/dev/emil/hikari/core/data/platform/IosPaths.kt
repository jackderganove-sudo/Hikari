package dev.emil.hikari.core.data.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask

/**
 * App-private storage: `Application Support/Hikari`, excluded from iCloud/iTunes backups
 * (the iOS counterpart of Android's no-backup files and disabled backups).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
object IosPaths {
    val appSupport: String by lazy {
        val fm = NSFileManager.defaultManager
        val base = fm.URLForDirectory(NSApplicationSupportDirectory, NSUserDomainMask, null, true, null)
            ?: error("no Application Support directory")
        val dir: NSURL = base.URLByAppendingPathComponent("Hikari", isDirectory = true) ?: error("no Hikari directory")
        fm.createDirectoryAtURL(dir, withIntermediateDirectories = true, attributes = null, error = null)
        dir.setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
        dir.path ?: error("no path")
    }

    /** DataStore file for [dev.emil.hikari.core.data.prefs.createPreferencesDataStore]. */
    val preferencesFile: String get() = "$appSupport/datastore/hikari.preferences_pb"
}
