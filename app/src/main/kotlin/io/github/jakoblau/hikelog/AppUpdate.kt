package io.github.jakoblau.hikelog

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Finds new releases on GitHub and installs them. Android only accepts them if they have the same signature. */
object AppUpdate {
    data class Release(val version: String, val apkUrl: String)

    const val INSTALL_RESULT = "io.github.jakoblau.hikelog.INSTALL_RESULT"
    private const val LATEST = "https://api.github.com/repos/Jakob-Lau/hike-log/releases/latest"
    private const val DOWNLOADS = "https://github.com/Jakob-Lau/hike-log/releases/download/"

    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""

    /** The latest release if it is newer than [installed]. Blocks. */
    @Throws(IOException::class)
    fun find(installed: String): Release? =
        parse(open(LATEST).inputStream.use { it.readBytes().decodeToString() })?.takeIf { isNewer(it.version, installed) }

    fun parse(json: String): Release? {
        val release = JSONObject(json)
        val assets = release.getJSONArray("assets")
        val url = (0 until assets.length()).map { assets.getJSONObject(it).getString("browser_download_url") }
            .find { it.startsWith(DOWNLOADS) && it.endsWith(".apk") }
        return url?.let { Release(release.getString("tag_name").removePrefix("v"), it) }
    }

    /** False for development builds, whose version is not a number. */
    fun isNewer(candidate: String, installed: String): Boolean {
        fun parts(version: String): List<Int>? = version.split('.').map { it.toIntOrNull() ?: return null }
        val new = parts(candidate) ?: return false
        val old = parts(installed) ?: return false
        for (i in 0 until maxOf(new.size, old.size)) {
            val difference = (new.getOrNull(i) ?: 0) - (old.getOrNull(i) ?: 0)
            if (difference != 0) return difference > 0
        }
        return false
    }

    /** Downloads the release and hands it to Android, which reports to [MainActivity] with [INSTALL_RESULT]. Blocks. */
    @Throws(IOException::class)
    fun install(context: Context, release: Release) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        // Android still asks for the first update. Later ones can go through without a question.
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                open(release.apkUrl).inputStream.use { apk ->
                    session.openWrite("app", 0, -1).use { out ->
                        apk.copyTo(out)
                        session.fsync(out)
                    }
                }
                val intent = Intent(context, MainActivity::class.java).setAction(INSTALL_RESULT)
                // Android adds the result to the intent, so it has to be mutable.
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
            }
        } catch (e: IOException) {
            installer.abandonSession(id)
            throw e
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 60_000
        setRequestProperty("User-Agent", "hike-log")
    }
}
