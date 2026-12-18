package com.subaru.teyesobd.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.subaru.teyesobd.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val changelog: String
)

/**
 * OTA-обновление приложения прямо на Teyes SPRO Plus по SIM-карте (через GitHub Releases).
 * Поддерживает кросс-доменные HTTPS-редиректы GitHub -> objects.githubusercontent.com.
 */
object OtaUpdater {

    private const val UPDATE_MANIFEST_URL =
        "https://github.com/platna/subaru-teyes-obd/releases/latest/download/update.json"

    suspend fun checkForUpdate(): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        try {
            val conn = openFollowingRedirects(UPDATE_MANIFEST_URL, timeoutMs = 12_000)
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    return@withContext Result.failure(IOException("HTTP ${conn.responseCode}"))
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val remoteCode = json.getInt("versionCode")
                val remoteName = json.getString("versionName")
                val apkUrl = json.getString("apkUrl")
                val changelog = json.optString("changelog", "Улучшения и исправления.")

                if (remoteCode > BuildConfig.VERSION_CODE) {
                    Result.success(
                        UpdateInfo(
                            versionCode = remoteCode,
                            versionName = remoteName,
                            apkUrl = apkUrl,
                            changelog = changelog
                        )
                    )
                } else {
                    Result.success(null)
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadApk(
        context: Context,
        apkUrl: String,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(updatesDir, "SubaruTeyesOBD-update.apk")
            if (outFile.exists()) outFile.delete()

            val conn = openFollowingRedirects(apkUrl, timeoutMs = 30_000)
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    return@withContext Result.failure(IOException("HTTP ${conn.responseCode}"))
                }
                val total = conn.contentLengthLong
                var downloaded = 0L
                val buffer = ByteArray(16 * 1024)

                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(outFile).use { output ->
                        var lastReportedPct = -1
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val pct = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else -1
                            if (pct != lastReportedPct || pct < 0) {
                                lastReportedPct = pct
                                withContext(Dispatchers.Main) {
                                    onProgress(pct, downloaded, total)
                                }
                            }
                        }
                        output.flush()
                    }
                }
                Result.success(outFile)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    private fun openFollowingRedirects(startUrl: String, timeoutMs: Int): HttpURLConnection {
        var currentUrl = startUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "SubaruTeyesOBD/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Пустой редирект ($code)")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IOException("Слишком много редиректов при загрузке обновления")
    }
}
