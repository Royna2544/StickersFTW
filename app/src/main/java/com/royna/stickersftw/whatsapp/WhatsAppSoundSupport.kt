package com.royna.stickersftw.whatsapp

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Which WhatsApp builds can be given sticker sounds.
 *
 * WhatsApp has no way to ask, so this goes by version. The two clients have
 * different floors: 2.26.48.10 is the documented one, but WhatsApp Business
 * rejected every pack with a sound until a fix that its developers place in
 * 2.26.49.71 (github.com/WhatsApp/stickers/issues/1185). */
object WhatsAppSoundSupport {
    private val minimumVersions = mapOf(
        WhatsAppContract.CONSUMER_PACKAGE to "2.26.48.10",
        WhatsAppContract.BUSINESS_PACKAGE to "2.26.49.71",
    )

    fun isSupportedBy(context: Context?, packageName: String?): Boolean {
        if (context == null || packageName == null || packageName !in minimumVersions) return false
        return supports(packageName, installedVersion(context, packageName))
    }

    /** Anything unrecognised is treated as unable, because the cost is not
     * symmetrical: a sound that was held back can be delivered later, while
     * one a client chokes on takes the pack down with it. */
    internal fun supports(packageName: String, versionName: String?): Boolean {
        val minimum = minimumVersions[packageName]?.let(::components) ?: return false
        val installed = versionName?.let(::components) ?: return false
        for (index in 0 until maxOf(minimum.size, installed.size)) {
            val difference = installed.getOrElse(index) { 0 }.compareTo(minimum.getOrElse(index) { 0 })
            if (difference != 0) return difference > 0
        }
        return true
    }

    /** "2.26.48.10" or "2.26.48.10-beta" as numbers, or null when it is not a
     * dotted version at all. */
    private fun components(version: String): List<Int>? =
        version.takeWhile { it.isDigit() || it == '.' }
            .split('.')
            .map { it.toIntOrNull() ?: return null }

    private fun installedVersion(context: Context, packageName: String): String? = try {
        val packageManager = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }.versionName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
}
