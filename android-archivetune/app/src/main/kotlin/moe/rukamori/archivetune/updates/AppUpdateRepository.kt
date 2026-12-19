/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.updates

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.utils.AppUpdateInstaller
import moe.rukamori.archivetune.utils.ReleaseInfo
import moe.rukamori.archivetune.utils.Updater
import java.io.File
import javax.inject.Inject

enum class EspressoUpdateChannel(val prefix: String, val label: String) {
    Aftermorning("aftermorning", "Aftermorning"),
    Midnightly("midnightly", "Midnightly");

    fun includes(tag: String): Boolean =
        tag.startsWith("$prefix-") && tag.removePrefix("$prefix-").toIntOrNull()?.let { it > 0 } == true
}

class AppUpdateRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val preferences = context.getSharedPreferences("espresso_updates", Context.MODE_PRIVATE)

    var channel: EspressoUpdateChannel
        get() = EspressoUpdateChannel.entries.firstOrNull { it.prefix == preferences.getString("channel", null) }
            ?: EspressoUpdateChannel.Midnightly
        set(value) {
            preferences.edit().putString("channel", value.prefix).apply()
        }

    suspend fun releases(forceRefresh: Boolean): List<ReleaseInfo> {
        val selectedChannel = channel
        return withContext(Dispatchers.IO) {
            Updater.getAllReleases(perPage = 100, forceRefresh = forceRefresh).getOrThrow().filter {
                !it.isDraft && selectedChannel.includes(it.tagName) && it.downloadUrl != null
            }
        }
    }

    suspend fun download(url: String, onProgress: (AppUpdateInstaller.Progress) -> Unit): File =
        EspressoUpdateService.download(context, url, onProgress)
}
