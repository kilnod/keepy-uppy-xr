package com.kilnod.keepyuppyxr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilnod.keepyuppyxr.game.DropEffectMode
import com.kilnod.keepyuppyxr.game.GameStats
import com.kilnod.keepyuppyxr.updater.ReleaseUpdateInfo

data class HudUiState(
    val stats: GameStats = GameStats(),
    val dropMode: DropEffectMode = DropEffectMode.MIX,
    val xrReady: Boolean = false,
    val statusLine: String = "Starting Android XR...",
    val handTrackingActive: Boolean = false,
    val floorDetected: Boolean = false,
    val offscreenCueActive: Boolean = false,
    val offscreenCueUrgent: Boolean = false,
    val versionName: String = "1.0.0",
    val versionCode: Int = 10000,
    val updateStatus: String = "",
    val availableUpdate: ReleaseUpdateInfo? = null,
    val updateDownloadProgress: Float? = null,
    val needsPermissions: Boolean = false
)

private val AuraColorScheme = darkColorScheme(
    primary = Color(0xFF26F0FF),
    onPrimary = Color(0xFF001C24),
    secondary = Color(0xFFFF406A),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFFFFD83B),
    background = Color(0xCC0A1324),
    surface = Color(0xDD101C33),
    onSurface = Color(0xFFF4FAFF)
)

@Composable
fun KeepyUppyHudScreen(
    state: HudUiState,
    onReleaseBalloon: () -> Unit,
    onCycleDropMode: () -> Unit,
    onRecalibrateFloor: () -> Unit,
    onResetRound: () -> Unit,
    onRequestPermissions: () -> Unit,
    onCheckUpdates: () -> Unit,
    onInstallUpdate: (ReleaseUpdateInfo) -> Unit
) {
    MaterialTheme(colorScheme = AuraColorScheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xDD0B1528),
            border = BorderStroke(1.5.dp, Color(0x8826F0FF))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "KEEPY UPPY XR",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF26F0FF),
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = state.statusLine,
                            fontSize = 12.sp,
                            color = Color(0xFFBFE9FF)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (state.handTrackingActive) Color(0x3334FFA0) else Color(0x33FFD83B),
                        border = BorderStroke(
                            1.dp,
                            if (state.handTrackingActive) Color(0xFF34FFA0) else Color(0xFFFFD83B)
                        )
                    ) {
                        Text(
                            text = if (state.handTrackingActive) "HANDS LIVE" else "TAP / PUCK",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (state.handTrackingActive) Color(0xFF66FFB8) else Color(0xFFFFE57F)
                        )
                    }
                }

                // Live Stats Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatCard(
                        modifier = Modifier.weight(1f),
                        label = "KEEP-UPS",
                        value = "${state.stats.currentKeepUps}",
                        sub = "Best ${state.stats.bestKeepUps}",
                        accent = Color(0xFF26F0FF)
                    )
                    StatCard(
                        modifier = Modifier.weight(1f),
                        label = "AIR TIME",
                        value = formatSeconds(state.stats.currentStreakSeconds),
                        sub = "Best ${formatSeconds(state.stats.bestStreakSeconds)}",
                        accent = Color(0xFFFFD83B)
                    )
                    StatCard(
                        modifier = Modifier.weight(1f),
                        label = "IN AIR",
                        value = "${state.stats.activeBalloons}",
                        sub = "Drops ${state.stats.totalDrops}",
                        accent = Color(0xFFFF4D79)
                    )
                }

                // Dynamic event / off-screen alert pill
                if (state.offscreenCueActive || state.stats.lastDropLabel.isNotBlank()) {
                    val alertColor = when {
                        state.offscreenCueUrgent -> Color(0xFFFF4444)
                        state.offscreenCueActive -> Color(0xFF26F0FF)
                        else -> Color(0xFFFFAA33)
                    }
                    val alertText = when {
                        state.offscreenCueUrgent -> "LOW BALLOON OUT OF VIEW — FOLLOW THE RED ARROW!"
                        state.offscreenCueActive -> "Balloon drifted out of view — follow the edge arrow"
                        else -> state.stats.lastDropLabel
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(alertColor.copy(alpha = 0.18f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = alertText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = alertColor
                        )
                    }
                }

                // Primary Release Balloon Action
                Button(
                    onClick = onReleaseBalloon,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFF3D6E),
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        text = "+ RELEASE NEW BALLOON",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp
                    )
                }

                // Secondary Controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onCycleDropMode,
                        modifier = Modifier.weight(1.3f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFF26F0FF))
                    ) {
                        Text(
                            text = "Drop: ${state.dropMode.name}",
                            fontSize = 12.sp,
                            color = Color(0xFF26F0FF),
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        onClick = onRecalibrateFloor,
                        modifier = Modifier.weight(1.1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFF66FFB8))
                    ) {
                        Text(
                            text = if (state.floorDetected) "Floor: Auto" else "Set Floor",
                            fontSize = 12.sp,
                            color = Color(0xFF66FFB8),
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        onClick = onResetRound,
                        modifier = Modifier.weight(0.85f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFFFFD83B))
                    ) {
                        Text(
                            text = "Reset",
                            fontSize = 12.sp,
                            color = Color(0xFFFFD83B),
                            maxLines = 1
                        )
                    }
                }

                // Tips & Permissions Banner
                if (state.needsPermissions) {
                    Button(
                        onClick = onRequestPermissions,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF26F0FF))
                    ) {
                        Text(
                            text = "Enable Hand Tracking & Room Floor Detection",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF001C24)
                        )
                    }
                } else {
                    Text(
                        text = "Hit, spike, or dribble balloons from any 3D angle (top, sides, or bottom), waft air from any direction to steer or lift them, or pinch your off-hand to release more!",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = Color(0xFFA6C9E2)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                // Footer: Version + Seamless In-Place GitHub Release Updater
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0x441B2D4F),
                    border = BorderStroke(1.dp, Color(0x44FFFFFF))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "v${state.versionName} (${state.versionCode})" +
                                    if (state.updateStatus.isNotBlank()) " · ${state.updateStatus}" else "",
                                fontSize = 11.sp,
                                color = Color(0xFFD0E8FF),
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            val update = state.availableUpdate
                            if (update != null) {
                                Button(
                                    onClick = { onInstallUpdate(update) },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34FFA0))
                                ) {
                                    Text(
                                        text = "Install ${update.tagName}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF002414)
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onCheckUpdates,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, Color(0x88FFFFFF))
                                ) {
                                    Text(
                                        text = "Check Updates",
                                        fontSize = 11.sp,
                                        color = Color(0xFFE6F4FF)
                                    )
                                }
                            }
                        }

                        val prog = state.updateDownloadProgress
                        if (prog != null) {
                            LinearProgressIndicator(
                                progress = { prog },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp),
                                color = Color(0xFF34FFA0),
                                trackColor = Color(0x33FFFFFF)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(
    modifier: Modifier,
    label: String,
    value: String,
    sub: String,
    accent: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = Color(0x55162644),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = accent
            )
            Text(
                text = value,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            Text(
                text = sub,
                fontSize = 10.sp,
                color = Color(0xFFB3D2EB)
            )
        }
    }
}

private fun formatSeconds(seconds: Float): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val mins = total / 60
    val secs = total % 60
    return if (mins > 0) "${mins}m ${secs}s" else "${secs}s"
}
