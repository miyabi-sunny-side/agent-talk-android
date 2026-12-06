package dev.miyabisun.agenttalk

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub Releases for newer signed APKs, verifies SHA-256 checksums, and installs updates
 * in-app via Android's standard PackageInstaller Session API.
 */
internal object AppUpdater {
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/miyabi-sunny-side/agent-talk-android/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun checkForUpdate(activity: Activity) {
        Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show()
        UiKit.ioExecutor.execute {
            val result = runCatching { fetchLatestRelease() }
            UiKit.mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                result.onSuccess { release ->
                    handleRelease(activity, release)
                }.onFailure { err ->
                    AlertDialog.Builder(activity)
                        .setTitle("更新の確認")
                        .setMessage(activity.getString(R.string.update_failed, err.message ?: err.javaClass.simpleName))
                        .setPositiveButton("閉じる", null)
                        .show()
                }
            }
        }
    }

    private fun fetchLatestRelease(): ReleaseInfo? {
        val req = Request.Builder()
            .url(LATEST_RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "agent-talk-android/${BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) throw IOException("GitHub API HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            return AppUpdaterLogic.parseLatestRelease(body)
        }
    }

    private fun handleRelease(activity: Activity, release: ReleaseInfo?) {
        val current = BuildConfig.VERSION_NAME
        if (release == null || !AppUpdaterLogic.isNewerVersion(current, release.version)) {
            AlertDialog.Builder(activity)
                .setTitle("更新の確認")
                .setMessage(activity.getString(R.string.update_up_to_date, current))
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val sizeText = AppUpdaterLogic.formatBytes(release.apkSizeBytes)
        val summary = buildString {
            append(activity.getString(R.string.update_available_msg, current, release.version, sizeText))
            if (release.notes.isNotBlank()) {
                append("\n\n")
                append(release.notes.take(400))
                if (release.notes.length > 400) append("…")
            }
        }
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.update_available_title, release.version))
            .setMessage(summary)
            .setNegativeButton("キャンセル", null)
            .setPositiveButton(R.string.update_download_action) { _, _ ->
                startUpdate(activity, release)
            }
            .show()
    }

    private fun startUpdate(activity: Activity, release: ReleaseInfo) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_msg)
                .setNegativeButton("キャンセル", null)
                .setPositiveButton(R.string.update_open_settings) { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}"),
                    )
                    activity.startActivity(intent)
                }
                .show()
            return
        }

        val progress = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.update_available_title, release.version))
            .setMessage(activity.getString(R.string.update_downloading, release.version))
            .setCancelable(false)
            .show()

        UiKit.ioExecutor.execute {
            val apkFile = File(activity.cacheDir, "update-${release.version}.apk")
            val outcome = runCatching {
                val expectedSha = release.checksumUrl?.let { fetchChecksum(it, release.apkName) }
                val actualSha = downloadApkWithSha256(release.apkUrl, apkFile)
                if (expectedSha != null && !expectedSha.equals(actualSha, ignoreCase = true)) {
                    throw IOException("SHA-256 検証に失敗しました（ファイルが破損している可能性があります）")
                }
                UiKit.mainHandler.post {
                    if (progress.isShowing) {
                        progress.setMessage(activity.getString(R.string.update_installing))
                    }
                }
                commitInstallSession(activity, apkFile)
            }
            apkFile.delete()
            UiKit.mainHandler.post {
                if (progress.isShowing) progress.dismiss()
                if (activity.isFinishing || activity.isDestroyed) return@post
                outcome.onFailure { err ->
                    AlertDialog.Builder(activity)
                        .setTitle("更新エラー")
                        .setMessage(activity.getString(R.string.update_failed, err.message ?: err.javaClass.simpleName))
                        .setPositiveButton("閉じる", null)
                        .show()
                }
            }
        }
    }

    private fun fetchChecksum(url: String, apkName: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "agent-talk-android/${BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("SHA256SUMS 取得エラー (HTTP ${resp.code})")
            val text = resp.body?.string().orEmpty()
            return AppUpdaterLogic.parseChecksumFor(text, apkName)
                ?: throw IOException("SHA256SUMS に対象 APK ($apkName) の記録がありません")
        }
    }

    private fun downloadApkWithSha256(url: String, dest: File): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "agent-talk-android/${BuildConfig.VERSION_NAME}")
            .build()
        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("APK ダウンロードエラー (HTTP ${resp.code})")
            val body = resp.body ?: throw IOException("空の APK 応答です")
            val tmp = File(dest.parentFile, "${dest.name}.part")
            try {
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            digest.update(buf, 0, read)
                            output.write(buf, 0, read)
                        }
                    }
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) throw IOException("一時 APK の配置に失敗しました")
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun commitInstallSession(activity: Activity, apkFile: File) {
        val installer = activity.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(activity.packageName)
            setSize(apkFile.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        val session = installer.openSession(sessionId)
        try {
            session.openWrite("base.apk", 0L, apkFile.length()).use { out ->
                FileInputStream(apkFile).use { input ->
                    input.copyTo(out)
                }
                session.fsync(out)
            }
            val callbackIntent = Intent(activity, UpdateInstallReceiver::class.java).apply {
                action = UpdateInstallReceiver.ACTION_INSTALL_RESULT
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            val pending = PendingIntent.getBroadcast(activity, sessionId, callbackIntent, flags)
            session.commit(pending.intentSender)
        } catch (t: Throwable) {
            session.abandon()
            throw t
        } finally {
            session.close()
        }
    }
}
