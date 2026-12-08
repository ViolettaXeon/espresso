/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.exoplayer.offline.Download
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.rukamori.archivetune.LocalDownloadUtil
import moe.rukamori.archivetune.R

private val ActionSize = 48.dp
private val HorizontalPadding = 4.dp

// Leave room for the capsule while the wordmark and toolbar scroll independently.
internal val FloatingMediaActionsMaxWidth = ActionSize * 3 + HorizontalPadding * 2 + 8.dp

@Composable
internal fun FloatingMediaActions(
    accountImageUrl: String?,
    hasUpdateAvailable: Boolean,
    disableAnimations: Boolean,
    onHistory: () -> Unit,
    onDownloads: () -> Unit,
    onAccount: () -> Unit,
    accountMenu: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val downloadUtil = LocalDownloadUtil.current
    val progressFlow = remember(downloadUtil) {
        downloadUtil.downloads.map { downloads -> activeProgress(downloads.values) }.distinctUntilChanged()
    }
    val activeProgress by progressFlow.collectAsStateWithLifecycle(initialValue = null)

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 3.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = HorizontalPadding, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onHistory, modifier = Modifier.size(ActionSize)) {
                Icon(painterResource(R.drawable.history), stringResource(R.string.history))
            }
            AnimatedVisibility(
                visible = activeProgress != null,
                enter = expandHorizontally(
                    expandFrom = Alignment.End,
                    animationSpec = if (disableAnimations) snap() else tween(160),
                ),
                exit = shrinkHorizontally(
                    shrinkTowards = Alignment.End,
                    animationSpec = if (disableAnimations) snap() else tween(160),
                ),
            ) {
                IconButton(onClick = onDownloads, modifier = Modifier.size(ActionSize)) {
                    Box(contentAlignment = Alignment.Center) {
                        val fraction = activeProgress?.fraction
                        val ringModifier = Modifier.size(33.dp)
                        val ringColor = MaterialTheme.colorScheme.onSurface
                        val trackColor = MaterialTheme.colorScheme.outlineVariant
                        if (fraction == null) {
                            CircularProgressIndicator(
                                modifier = ringModifier,
                                color = ringColor,
                                trackColor = trackColor,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            CircularProgressIndicator(
                                progress = { fraction },
                                modifier = ringModifier,
                                color = ringColor,
                                trackColor = trackColor,
                                strokeWidth = 2.dp,
                            )
                        }
                        Icon(
                            painter = painterResource(R.drawable.download),
                            contentDescription = stringResource(R.string.espresso_open_download_queue),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = onAccount, modifier = Modifier.size(ActionSize)) {
                    BadgedBox(badge = { if (hasUpdateAvailable) Badge() }) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.account), stringResource(R.string.espresso_account_settings))
                            if (!accountImageUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = accountImageUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(32.dp).clip(CircleShape),
                                )
                            }
                        }
                    }
                }
                accountMenu()
            }
        }
    }
}

private data class ActiveProgress(val fraction: Float?)

private fun activeProgress(downloads: Collection<Download>): ActiveProgress? {
    var count = 0
    var hasKnownProgress = false
    var percentTotal = 0f
    for (download in downloads) {
        when (download.state) {
            Download.STATE_QUEUED, Download.STATE_RESTARTING, Download.STATE_DOWNLOADING -> {
                count++
                val percent = download.percentDownloaded
                if (percent >= 0f) {
                    hasKnownProgress = true
                    percentTotal += percent.coerceAtMost(100f)
                }
            }
        }
    }
    if (count == 0) return null
    return ActiveProgress(fraction = percentTotal.div(100f * count).takeIf { hasKnownProgress })
}
