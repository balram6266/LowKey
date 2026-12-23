package com.lowkey.music.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import coil3.compose.AsyncImage
import com.lowkey.music.BuildConfig
import com.lowkey.music.data.remote.update.AppUpdateInfo
import com.lowkey.music.data.remote.update.AppUpdateManager
import com.lowkey.music.data.remote.update.AppUpdateState
import com.lowkey.music.data.remote.update.ChangelogBlock
import com.lowkey.music.data.remote.update.ReleaseNotesSanitizer
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class AppUpdateViewModel @Inject constructor(
    private val appUpdateManager: AppUpdateManager
) : ViewModel() {

    val updateState: StateFlow<AppUpdateState> = appUpdateManager.state
    val whatsNewNotes: StateFlow<String?> = appUpdateManager.whatsNewNotes

    init {
        appUpdateManager.checkWhatsNewOnLaunch()
        appUpdateManager.checkForUpdate(manual = false)
    }

    fun checkManually() = appUpdateManager.checkForUpdate(manual = true)
    fun checkOnResume() = appUpdateManager.checkOnResume()
    fun openFromNotification() = appUpdateManager.checkForUpdate(manual = false, ignoreDismissed = true)
    fun dismissForLater(info: AppUpdateInfo) = appUpdateManager.dismissForLater(info)
    fun startDownload(info: AppUpdateInfo) = appUpdateManager.startUpdateDownload(info)
    fun installApk(file: File) = appUpdateManager.installApk(file)
    fun dismiss() = appUpdateManager.cancelDownloadOrDismiss()
    fun acknowledgeWhatsNew() = appUpdateManager.acknowledgeWhatsNew()
}

@Composable
fun AppUpdateDialog(
    state: AppUpdateState,
    onCancel: () -> Unit,
    onLater: (AppUpdateInfo) -> Unit,
    onUpdate: (AppUpdateInfo) -> Unit,
    onInstallApk: (File) -> Unit
) {
    if (state is AppUpdateState.Idle) return
    val palette = LocalDynamicPalette.current
    val context = LocalContext.current

    val isDownloading = state is AppUpdateState.Downloading
    Dialog(
        onDismissRequest = {
            when (state) {
                is AppUpdateState.Available -> onLater(state.info)
                is AppUpdateState.Downloading -> Unit // Only explicit Cancel stops active download
                else -> onCancel()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isDownloading,
            dismissOnClickOutside = !isDownloading
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .liquidGlass(
                    shape = RoundedCornerShape(28.dp),
                    tintColor = Color(0xFF0E1320),
                    tintAlpha = 0.94f,
                    shadowElevation = 24.dp
                )
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (state) {
                is AppUpdateState.Checking -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = palette.tertiaryAccent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(26.dp)
                        )
                        Column {
                            Text(
                                text = "Checking for Updates…",
                                style = MaterialTheme.typography.titleLarge,
                                color = LowKeyColors.InkPrimary
                            )
                            Text(
                                text = "Contacting GitHub Releases",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }
                    DialogActionButtons(
                        cancelLabel = "Cancel",
                        confirmLabel = null,
                        onCancel = onCancel,
                        onConfirm = {}
                    )
                }

                is AppUpdateState.UpToDate -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = LowKeyColors.OpusTeal,
                            modifier = Modifier.size(30.dp)
                        )
                        Column {
                            Text(
                                text = "You're Up to Date",
                                style = MaterialTheme.typography.titleLarge,
                                color = LowKeyColors.InkPrimary
                            )
                            Text(
                                text = "LowKey Music v${state.currentVersion} is the latest release.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }
                    DialogActionButtons(
                        cancelLabel = "Close",
                        confirmLabel = null,
                        onCancel = onCancel,
                        onConfirm = {}
                    )
                }

                is AppUpdateState.Available -> {
                    val info = state.info
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .liquidGlassPill(isSelected = true, accentColor = palette.tertiaryAccent)
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "Update available",
                                style = LowKeyTextStyles.TabularBadge,
                                color = LowKeyColors.InkPrimary
                            )
                        }
                        val sizeLabel = formatApkSize(info.apkSizeBytes)
                        if (sizeLabel.isNotBlank()) {
                            Text(
                                text = sizeLabel,
                                style = LowKeyTextStyles.TabularBadge,
                                color = palette.tertiaryAccent
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(palette.tertiaryAccent.copy(alpha = 0.20f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NewReleases,
                                contentDescription = null,
                                tint = palette.tertiaryAccent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Version ${info.tagName} is available",
                                style = MaterialTheme.typography.headlineMedium,
                                color = LowKeyColors.InkPrimary
                            )
                            Text(
                                text = "Installed: v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }

                    Text(
                        text = "CHANGELOG",
                        style = MaterialTheme.typography.labelSmall,
                        color = LowKeyColors.InkTertiary
                    )

                    SanitizedChangelogCard(rawNotes = info.releaseNotes)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { onLater(info) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Later",
                                style = MaterialTheme.typography.labelLarge,
                                color = LowKeyColors.InkSecondary
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1.4f)
                                .clip(RoundedCornerShape(50))
                                .background(palette.tertiaryAccent)
                                .tactileClickable { onUpdate(info) }
                                .padding(vertical = 13.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (info.hasApkAsset) "Update" else "Open Release",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = Color.Black
                            )
                        }
                    }
                }

                is AppUpdateState.Downloading -> {
                    val pct = (state.progress * 100).toInt().coerceIn(0, 100)
                    val speedStr = formatSpeed(state.speedBytesPerSec)
                    val sizeDetail = buildString {
                        if (state.totalBytes > 0L) {
                            append(formatApkSize(state.downloadedBytes))
                            append(" / ")
                            append(formatApkSize(state.totalBytes))
                        } else if (state.downloadedBytes > 0L) {
                            append(formatApkSize(state.downloadedBytes))
                        }
                        if (speedStr.isNotBlank()) {
                            if (isNotEmpty()) append(" • ")
                            append(speedStr)
                        }
                    }
                    Text(
                        text = "Downloading Update…",
                        style = MaterialTheme.typography.headlineMedium,
                        color = LowKeyColors.InkPrimary
                    )
                    Text(
                        text = "LowKey Music v${state.info.versionName} • $pct%",
                        style = LowKeyTextStyles.TabularBadge,
                        color = palette.tertiaryAccent
                    )
                    if (sizeDetail.isNotBlank()) {
                        Text(
                            text = sizeDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = LowKeyColors.InkSecondary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { state.progress },
                        color = palette.tertiaryAccent,
                        trackColor = Color.White.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                    )
                    DialogActionButtons(
                        cancelLabel = "Cancel",
                        confirmLabel = null,
                        onCancel = onCancel,
                        onConfirm = {}
                    )
                }

                is AppUpdateState.ReadyToInstall -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = LowKeyColors.OpusTeal,
                            modifier = Modifier.size(28.dp)
                        )
                        Column {
                            Text(
                                text = "Ready to Install",
                                style = MaterialTheme.typography.headlineMedium,
                                color = LowKeyColors.InkPrimary
                            )
                            Text(
                                text = "Tap Install to finish updating to v${state.info.versionName}.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }
                    DialogActionButtons(
                        cancelLabel = "Cancel",
                        confirmLabel = "Install",
                        onCancel = onCancel,
                        onConfirm = { onInstallApk(state.apkFile) }
                    )
                }

                is AppUpdateState.Error -> {
                    Text(
                        text = "Update Failed",
                        style = MaterialTheme.typography.headlineMedium,
                        color = LowKeyColors.InkPrimary
                    )
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = LowKeyColors.InkSecondary
                    )
                    val retryTarget = state.retryInfo
                    DialogActionButtons(
                        cancelLabel = "Cancel",
                        confirmLabel = when {
                            retryTarget != null -> "Retry"
                            state.fallbackUrl != null -> "Open GitHub"
                            else -> null
                        },
                        onCancel = onCancel,
                        onConfirm = {
                            if (retryTarget != null) {
                                onUpdate(retryTarget)
                            } else {
                                state.fallbackUrl?.let { url ->
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                        )
                                    }
                                }
                                onCancel()
                            }
                        }
                    )
                }

                AppUpdateState.Idle -> Unit
            }
        }
    }
}

@Composable
fun WhatsNewDialog(
    versionName: String,
    releaseNotes: String,
    onDismiss: () -> Unit
) {
    val palette = LocalDynamicPalette.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .liquidGlass(
                    shape = RoundedCornerShape(28.dp),
                    tintColor = Color(0xFF0E1320),
                    tintAlpha = 0.94f,
                    shadowElevation = 24.dp
                )
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(palette.tertiaryAccent.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = palette.tertiaryAccent,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column {
                    Text(
                        text = "What's New in v$versionName",
                        style = MaterialTheme.typography.headlineMedium,
                        color = LowKeyColors.InkPrimary
                    )
                    Text(
                        text = "Installed update highlights",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LowKeyColors.InkSecondary
                    )
                }
            }

            SanitizedChangelogCard(rawNotes = releaseNotes)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(50))
                    .background(palette.tertiaryAccent)
                    .tactileClickable(onClick = onDismiss)
                    .padding(vertical = 13.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Got It",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.Black
                )
            }
        }
    }
}

@Composable
private fun SanitizedChangelogCard(rawNotes: String) {
    val blocks = remember(rawNotes) { ReleaseNotesSanitizer.parse(rawNotes) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp, max = 270.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (blocks.isEmpty()) {
            Text(
                text = "New features, audio & playback improvements, and bug fixes.",
                style = MaterialTheme.typography.bodyMedium,
                color = LowKeyColors.InkSecondary
            )
        } else {
            blocks.forEach { block ->
                when (block) {
                    is ChangelogBlock.Heading -> {
                        Text(
                            text = block.text,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = LowKeyColors.InkPrimary
                        )
                    }
                    is ChangelogBlock.Bullet -> {
                        Text(
                            text = "• ${block.text}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = LowKeyColors.InkSecondary
                        )
                    }
                    is ChangelogBlock.Paragraph -> {
                        Text(
                            text = block.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LowKeyColors.InkSecondary
                        )
                    }
                    is ChangelogBlock.Image -> {
                        AsyncImage(
                            model = block.url,
                            contentDescription = block.alt ?: "Release preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 80.dp, max = 160.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogActionButtons(
    cancelLabel: String,
    confirmLabel: String?,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    val palette = LocalDynamicPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .liquidGlassPill()
                .tactileClickable(onClick = onCancel)
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = cancelLabel,
                style = MaterialTheme.typography.labelLarge,
                color = LowKeyColors.InkSecondary
            )
        }

        if (confirmLabel != null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(palette.tertiaryAccent)
                    .tactileClickable(onClick = onConfirm)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = confirmLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.Black
                )
            }
        }
    }
}

private fun formatApkSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}

private fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return ""
    return if (bytesPerSec >= 1024L * 1024L) {
        String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
    } else {
        String.format(Locale.US, "%d KB/s", (bytesPerSec / 1024L).coerceAtLeast(1L))
    }
}
