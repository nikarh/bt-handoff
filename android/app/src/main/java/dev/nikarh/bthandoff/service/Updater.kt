package dev.nikarh.bthandoff.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.core.Store
import dev.nikarh.bthandoff.core.Updates
import dev.nikarh.bthandoff.ui.SettingsActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updates from the releases on GitHub. Once a day (HandoffService), while the setting is on, it asks GitHub for the
 * latest release and says in a notification when it is newer than this build. Installing it, when asked: the APK is
 * downloaded, must be this app, signed with the same key as this one, of a later version code, and then goes to
 * Android's package installer, which asks the user (or not, once this app installed itself).
 */
object Updater {
    /** The newer release, when there is one. */
    val available = MutableStateFlow<Updates.Release?>(null)

    /** What the install is doing or why it failed, null when there's nothing to say. */
    val progress = MutableStateFlow<String?>(null)

    const val CHECK_EVERY_MS = 24L * 3600 * 1000

    fun version(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""

    /** Asks GitHub; false when it couldn't be reached. */
    suspend fun check(ctx: Context): Boolean =
        withContext(Dispatchers.IO) {
            val latest =
                try {
                    fetch(ctx)
                } catch (e: IOException) {
                    Log.i(TAG, "update check: $e")
                    return@withContext false
                } catch (e: JSONException) {
                    Log.i(TAG, "update check: $e")
                    return@withContext false
                }
            val release = latest?.takeIf { Updates.newer(it.version, version(ctx)) }
            available.value = release
            val store = Store(ctx)
            if (release != null && store.updateNotified != release.version) {
                notify(ctx, release)
                store.updateNotified = release.version
            }
            true
        }

    /** The latest release, never a pre-release (so never the `latest` of main), if it is one this app would take. */
    private fun fetch(ctx: Context): Updates.Release? {
        val c = URL(Updates.LATEST).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "bt-handoff/${version(ctx)}")
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        try {
            if (c.responseCode == 404) return null // no release yet
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if (o.optBoolean("prerelease") || o.optBoolean("draft")) return null
            val assets = o.getJSONArray("assets")
            val apk =
                (0 until assets.length())
                    .map(assets::getJSONObject)
                    .firstOrNull { it.optString("name") == Updates.APK }
                    ?.optString("browser_download_url")
            return Updates.release(o.getString("tag_name"), apk)
        } finally {
            c.disconnect()
        }
    }

    private fun notify(
        ctx: Context,
        r: Updates.Release,
    ) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, SettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(
            NOTIFICATION,
            Notification
                .Builder(ctx, HandoffService.CHANNEL_UPDATES)
                .setSmallIcon(R.drawable.ic_update)
                .setContentTitle(ctx.getString(R.string.update_title, r.version))
                .setContentText(ctx.getString(R.string.update_text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Whether Android lets this app install packages; if not, opens the setting that allows it. */
    fun mayInstall(ctx: Context): Boolean {
        if (ctx.packageManager.canRequestPackageInstalls()) return true
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${ctx.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return false
    }

    suspend fun install(
        ctx: Context,
        r: Updates.Release,
    ) = withContext(Dispatchers.IO) {
        progress.value = ctx.getString(R.string.update_downloading, r.version)
        val file = File(ctx.cacheDir, "update.apk")
        val error =
            runCatching {
                download(r.apk, file)
                verify(ctx, file) ?: commit(ctx, file).let { null }
            }.getOrElse { it.message ?: it.toString() }
        if (error != null) {
            file.delete()
            progress.value = ctx.getString(R.string.update_failed, error)
        }
    }

    private fun download(
        url: String,
        to: File,
    ) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            check(c.contentLengthLong in 1..MAX_APK) { "unexpected size" }
            c.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
        } finally {
            c.disconnect()
        }
    }

    /** Why the downloaded APK mustn't be installed, or null when it may. */
    private fun verify(
        ctx: Context,
        apk: File,
    ): String? {
        val pm = ctx.packageManager
        val new = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return "not an APK"
        val mine = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return when {
            new.packageName != ctx.packageName -> "another app"
            signers(new).isEmpty() || signers(new) != signers(mine) -> "signed with another key"
            new.longVersionCode <= mine.longVersionCode -> "not newer than this one"
            else -> null
        }
    }

    private fun signers(p: PackageInfo): Set<String> =
        p.signingInfo
            ?.apkContentsSigners
            ?.map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
            ?.toSet()
            .orEmpty()

    private fun commit(
        ctx: Context,
        apk: File,
    ) {
        val installer = ctx.packageManager.packageInstaller
        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(ctx.packageName)
                setSize(apk.length())
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val done =
                PendingIntent.getBroadcast(
                    ctx,
                    id,
                    Intent(ctx, InstallReceiver::class.java).setPackage(ctx.packageName),
                    // Mutable: the installer adds the result to it
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
            session.commit(done.intentSender)
        }
        apk.delete()
        progress.value = ctx.getString(R.string.update_installing)
    }

    private const val TAG = "BtHandoff"
    private const val NOTIFICATION = 3
    private const val MAX_APK = 200L * 1024 * 1024
}

/** The package installer's answer: asks the user when it needs to, or says why it didn't install. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(
        ctx: Context,
        intent: Intent,
    ) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let {
                    ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                Updater.progress.value = null
            }

            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "refused"
                Updater.progress.value = ctx.getString(R.string.update_failed, why)
            }
        }
    }
}
