package com.local.autoledger.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.local.autoledger.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import org.json.JSONObject

internal object ReleaseUpdates {
    private const val REPOSITORY = "Thomas-byte007/AutoLedger"
    private const val API = "https://api.github.com/repos/$REPOSITORY/releases/latest"
    private const val ASSET_PREFIX = "/$REPOSITORY/releases/download/"
    private const val MAX_APK_BYTES = 100L * 1024 * 1024
    private const val MAX_RELEASE_BYTES = 512 * 1024
    private val hosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
    private val versionPattern = Regex("""v?(\d+)\.(\d+)\.(\d+)""")
    private val digestPattern = Regex("sha256:[0-9a-fA-F]{64}")

    data class Release(val version: String, val notes: String, val url: URI, val size: Long, val digest: String?)

    fun check(): Release? = fetch(URI(API)) { response ->
        if (response.responseCode == 404) return@fetch null
        ensureSuccess(response)
        val bytes = response.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (output.size() + count > MAX_RELEASE_BYTES) throw IOException("Release metadata too large")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        parseRelease(JSONObject(bytes.toString(Charsets.UTF_8)), BuildConfig.VERSION_NAME)
    }

    internal fun parseRelease(json: JSONObject, installed: String): Release? {
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val tag = json.getString("tag_name")
        val next = versionParts(tag) ?: return null
        val current = versionParts(installed) ?: return null
        val firstDifference = next.zip(current).firstOrNull { (a, b) -> a != b }
        if (firstDifference == null || firstDifference.first < firstDifference.second) return null
        val assets = json.getJSONArray("assets")
        val filename = "AutoLedger-v${tag.removePrefix("v")}-release.apk"
        val apk = (0 until assets.length()).map(assets::getJSONObject)
            .singleOrNull { it.optString("name") == filename } ?: throw IOException("Release APK missing")
        val url = URI(apk.getString("browser_download_url"))
        if (!trusted(url) || url.host != "github.com" || !url.path.startsWith(ASSET_PREFIX)) {
            throw IOException("Unexpected APK source")
        }
        val size = apk.getLong("size")
        if (size !in 1..MAX_APK_BYTES) throw IOException("Unexpected APK size")
        val digest = apk.optString("digest").takeIf(digestPattern::matches)?.substringAfter(':')
        return Release(tag.removePrefix("v"), json.optString("body").take(1800), url, size, digest)
    }

    fun download(context: Context, release: Release): File {
        val target = staged(context)
        check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val tmp = File.createTempFile("download-", ".apk", target.parentFile)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            fetch(release.url) { response ->
                ensureSuccess(response)
                response.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            total += count
                            if (total > release.size) throw IOException("APK exceeds expected size")
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                        }
                        if (total != release.size) throw IOException("Incomplete APK")
                    }
                }
            }
            if (release.digest != null && !digest.digest().joinToString("") { "%02x".format(it) }.equals(release.digest, true)) {
                throw VerificationFailure()
            }
            verify(context, tmp)
            if (!tmp.renameTo(target)) throw IOException("Unable to stage APK")
            return target
        } finally {
            tmp.delete()
        }
    }

    fun staged(context: Context): File = File(context.cacheDir, "updates/latest.apk")

    fun verify(context: Context, apk: File) {
        val manager = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        @Suppress("DEPRECATION")
        val archive = manager.getPackageArchiveInfo(apk.absolutePath, flags) ?: throw VerificationFailure()
        @Suppress("DEPRECATION")
        val installed = manager.getPackageInfo(context.packageName, flags)
        val installedSigners = signers(installed)
        if (archive.packageName != context.packageName || code(archive) <= code(installed) ||
            installedSigners.isEmpty() || signers(archive) != installedSigners) throw VerificationFailure()
    }

    @Suppress("DEPRECATION")
    private fun code(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) {
        info.signingInfo?.apkContentsSigners.orEmpty().toSet()
    } else info.signatures.orEmpty().toSet()

    private fun versionParts(name: String): List<Int>? =
        versionPattern.matchEntire(name)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return null }

    private fun trusted(url: URI): Boolean =
        url.scheme == "https" && url.host in hosts && url.userInfo == null && url.port == -1

    private fun <T> fetch(url: URI, remaining: Int = 4, read: (HttpURLConnection) -> T): T {
        if (!trusted(url)) throw IOException("Untrusted update host")
        val connection = url.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("User-Agent", "AutoLedger")
            if (url.host == "api.github.com") connection.setRequestProperty("Accept", "application/vnd.github+json")
            if (connection.responseCode in listOf(301, 302, 303, 307, 308)) {
                val location = connection.getHeaderField("Location") ?: throw IOException("Missing redirect")
                if (remaining == 0) throw IOException("Too many redirects")
                return fetch(url.resolve(location), remaining - 1, read)
            }
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun ensureSuccess(connection: HttpURLConnection) {
        if (connection.responseCode != 200) throw IOException("Unexpected HTTP status")
    }

    class VerificationFailure : IOException()
}
