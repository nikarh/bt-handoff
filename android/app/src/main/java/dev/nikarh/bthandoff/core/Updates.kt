package dev.nikarh.bthandoff.core

/**
 * Which release is newer than this build, for the update check (service/Updater.kt). Builds of main carry the version
 * of the release before them with a suffix (0.1.0-dev.205+abc1234), so only major.minor.patch count: a build of main
 * after 0.1.0 is told about 0.1.1, never about 0.1.0.
 */
object Updates {
    const val REPO = "nikarh/bt-handoff"
    const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    const val APK = "bt-handoff.apk"
    private const val DOWNLOADS = "https://github.com/$REPO/releases/download/"

    data class Release(
        val version: String,
        val apk: String,
    )

    /** A release from GitHub's answer, if it is one this app would install: vX.Y.Z, its APK from this repository. */
    fun release(
        tag: String,
        apkUrl: String?,
    ): Release? {
        val version = tag.removePrefix("v")
        if (core(version) == null || version != core(version)!!.joinToString(".")) return null
        if (apkUrl == null || apkUrl != "$DOWNLOADS$tag/$APK") return null
        return Release(version, apkUrl)
    }

    fun newer(
        remote: String,
        local: String,
    ): Boolean {
        val r = core(remote) ?: return false
        val l = core(local) ?: return false
        for (i in 0..2) if (r[i] != l[i]) return r[i] > l[i]
        return false
    }

    private fun core(v: String) =
        Regex("""^(\d{1,6})\.(\d{1,6})\.(\d{1,6})""")
            .find(v)
            ?.groupValues
            ?.drop(1)
            ?.map(String::toInt)
}
