package com.tblz.tvlauncher.engine

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object LauncherUpdateManager {
    private const val RELEASE_API = "https://api.github.com/repos/a77ila2000/TBLZ-TVLauncher/releases/latest"
    private const val MAX_APK_BYTES = 100L * 1024 * 1024
    private const val MAX_CHECKSUM_BYTES = 512L
    private val client = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS).build()

    data class Release(val version: String, val apkUrl: String, val checksumUrl: String)

    fun installedVersion(context: Context): String = packageInfo(context, context.packageName).versionName.orEmpty()

    fun isNewer(release: Release, context: Context): Boolean =
        compareVersions(release.version, installedVersion(context)) > 0

    fun latestRelease(): Release {
        val request = Request.Builder()
            .url(RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "TBLZ-TVLauncher")
            .build()
        val json = client.newCall(request).execute().use { response ->
            requireTrustedResponse(response.request.url.host)
            check(response.isSuccessful) { "GitHub 응답 오류" }
            JSONObject(response.body?.string() ?: error("빈 GitHub 응답"))
        }

        val tag = json.getString("tag_name")
        val version = tag.removePrefix("v")
        require(version.matches(Regex("\\d+(\\.\\d+){1,3}"))) { "지원하지 않는 버전 형식" }
        val assets = json.getJSONArray("assets")
        var apkUrl: String? = null
        var checksumUrl: String? = null
        for (index in 0 until assets.length()) {
            val asset = assets.getJSONObject(index)
            when (asset.getString("name")) {
                "TBLZ-TVLauncher-$tag-release.apk" -> apkUrl = asset.getString("browser_download_url")
                "TBLZ-TVLauncher-$tag-release.apk.sha256" -> checksumUrl = asset.getString("browser_download_url")
            }
        }

        return Release(version, apkUrl ?: error("릴리스 APK가 없습니다"), checksumUrl ?: error("APK 체크섬이 없습니다"))
            .also { requireTrustedReleaseUrl(it.apkUrl); requireTrustedReleaseUrl(it.checksumUrl) }
    }

    fun downloadAndVerify(context: Context, release: Release): File {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(directory, "TBLZ-TVLauncher-${release.version}.apk")
        try {
            val expectedHash = downloadBytes(release.checksumUrl, MAX_CHECKSUM_BYTES)
                .toString(Charsets.UTF_8)
                .trim()
                .split(Regex("\\s+"))[0]
            require(expectedHash.matches(Regex("[0-9a-fA-F]{64}"))) { "체크섬 형식이 올바르지 않습니다" }

            downloadFile(release.apkUrl, apk)
            require(sha256(apk).equals(expectedHash, ignoreCase = true)) { "APK 체크섬이 일치하지 않습니다" }

            val info = archivePackageInfo(context.packageManager, apk)
            require(info.packageName == context.packageName) { "다른 앱의 APK입니다" }
            require(info.versionName == release.version) { "릴리스 버전과 APK 버전이 다릅니다" }
            val current = packageInfo(context, context.packageName)
            require(longVersionCode(info) > longVersionCode(current)) { "설치된 버전보다 최신이 아닙니다" }
            return apk
        } catch (error: Exception) {
            apk.delete()
            throw error
        }
    }

    fun installUri(context: Context, apk: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)

    private fun downloadFile(url: String, file: File) {
        val request = Request.Builder().url(url).header("User-Agent", "TBLZ-TVLauncher").build()
        client.newCall(request).execute().use { response ->
            requireTrustedResponse(response.request.url.host)
            check(response.isSuccessful) { "APK 다운로드 실패" }
            val body = response.body ?: error("빈 APK 응답")
            require(body.contentLength() in 1..MAX_APK_BYTES) { "APK 크기가 올바르지 않습니다" }
            body.byteStream().use { input ->
                FileOutputStream(file).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_APK_BYTES) { "APK가 너무 큽니다" }
                        output.write(buffer, 0, count)
                    }
                    require(total > 0) { "다운로드된 APK가 비어 있습니다" }
                }
            }
        }
    }

    private fun downloadBytes(url: String, maxBytes: Long): ByteArray {
        val request = Request.Builder().url(url).header("User-Agent", "TBLZ-TVLauncher").build()
        return client.newCall(request).execute().use { response ->
            requireTrustedResponse(response.request.url.host)
            check(response.isSuccessful) { "체크섬 다운로드 실패" }
            val body = response.body ?: error("빈 체크섬 응답")
            require(body.contentLength() in 1..maxBytes) { "체크섬 파일 크기가 올바르지 않습니다" }
            body.bytes().also { require(it.size.toLong() <= maxBytes) { "체크섬 파일이 너무 큽니다" } }
        }
    }

    private fun requireTrustedReleaseUrl(url: String) {
        val uri = Uri.parse(url)
        require(uri.scheme == "https" && uri.host == "github.com" &&
            uri.path.orEmpty().startsWith("/a77ila2000/TBLZ-TVLauncher/releases/download/")) {
            "신뢰할 수 없는 릴리스 주소"
        }
    }

    private fun requireTrustedResponse(host: String) {
        require(host == "api.github.com" || host == "github.com" ||
            host == "release-assets.githubusercontent.com" || host == "objects.githubusercontent.com") {
            "신뢰할 수 없는 다운로드 서버"
        }
    }

    private fun packageInfo(context: Context, packageName: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }

    private fun archivePackageInfo(manager: PackageManager, apk: File): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(0))
                ?: error("APK 정보를 읽을 수 없습니다")
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageArchiveInfo(apk.path, 0) ?: error("APK 정보를 읽을 수 없습니다")
        }

    private fun longVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()

    private fun compareVersions(left: String, right: String): Int {
        val a = left.split('.').mapNotNull(String::toIntOrNull)
        val b = right.split('.').mapNotNull(String::toIntOrNull)
        for (index in 0 until maxOf(a.size, b.size)) {
            val compared = (a.getOrElse(index) { 0 }).compareTo(b.getOrElse(index) { 0 })
            if (compared != 0) return compared
        }
        return 0
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
