package com.kilnod.keepyuppyxr

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import com.kilnod.keepyuppyxr.ui.HudUiState
import com.kilnod.keepyuppyxr.ui.KeepyUppyHudScreen
import com.kilnod.keepyuppyxr.updater.GitHubReleaseUpdater
import com.kilnod.keepyuppyxr.updater.ReleaseUpdateInfo
import com.kilnod.keepyuppyxr.xr.XrGameController
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private val XR_PERMISSIONS = arrayOf(
            "android.permission.HEAD_TRACKING",
            "android.permission.HAND_TRACKING",
            "android.permission.SCENE_UNDERSTANDING_COARSE"
        )
    }

    private var xrSession: Session? = null
    private var gameController: XrGameController? = null

    private val hudState = mutableStateOf(
        HudUiState(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE
        )
    )

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        updatePermissionFlag()
        gameController?.reconfigurePermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        xrSession = runCatching {
            when (val result = Session.create(this)) {
                is SessionCreateSuccess -> result.session
                else -> {
                    Log.w(TAG, "XR Session unavailable: $result")
                    null
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to create XR Session (running non-XR fallback): ${err.message}")
        }.getOrNull()

        val controller = XrGameController(
            context = this,
            session = xrSession,
            scope = lifecycleScope
        ) { engine, snapshot ->
            runOnUiThread {
                hudState.value = hudState.value.copy(
                    stats = engine.stats,
                    dropMode = engine.dropEffectMode,
                    xrReady = snapshot.xrReady,
                    statusLine = snapshot.statusLine,
                    handTrackingActive = snapshot.handTrackingActive,
                    floorDetected = snapshot.floorDetected,
                    offscreenCueActive = snapshot.offscreenCueActive,
                    offscreenCueUrgent = snapshot.offscreenCueUrgent
                )
            }
        }
        gameController = controller

        setContent {
            KeepyUppyHudScreen(
                state = hudState.value,
                onReleaseBalloon = { controller.releaseNewBalloon() },
                onCycleDropMode = { controller.cycleDropMode() },
                onRecalibrateFloor = { controller.recalibrateFloor() },
                onResetRound = { controller.resetRound() },
                onRequestPermissions = { requestMissingXrPermissions() },
                onCheckUpdates = { checkForUpdates(manual = true) },
                onInstallUpdate = { release -> downloadAndInstallUpdate(release) }
            )
        }

        updatePermissionFlag()
        if (hudState.value.needsPermissions && xrSession != null) {
            requestMissingXrPermissions()
        }

        controller.start()
        checkForUpdates(manual = false)
    }

    override fun onDestroy() {
        gameController?.dispose()
        gameController = null
        super.onDestroy()
    }

    private fun updatePermissionFlag() {
        val missing = XR_PERMISSIONS.any { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }
        hudState.value = hudState.value.copy(needsPermissions = missing && xrSession != null)
    }

    private fun requestMissingXrPermissions() {
        val toRequest = XR_PERMISSIONS.filter { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
        if (toRequest.isNotEmpty()) {
            permissionLauncher.launch(toRequest)
        }
    }

    private fun checkForUpdates(manual: Boolean) {
        if (manual) {
            hudState.value = hudState.value.copy(updateStatus = "Checking GitHub...")
        }
        lifecycleScope.launch {
            val result = GitHubReleaseUpdater.checkForUpdate(
                githubRepo = BuildConfig.GITHUB_REPO,
                currentVersionCode = BuildConfig.VERSION_CODE
            )
            result.onSuccess { release ->
                hudState.value = if (release != null) {
                    hudState.value.copy(
                        availableUpdate = release,
                        updateStatus = "Update ${release.tagName} ready"
                    )
                } else {
                    hudState.value.copy(
                        availableUpdate = null,
                        updateStatus = if (manual) "Up to date" else ""
                    )
                }
            }.onFailure { err ->
                if (manual) {
                    hudState.value = hudState.value.copy(
                        updateStatus = "Check failed: ${err.message?.take(36) ?: "offline"}"
                    )
                }
            }
        }
    }

    private fun downloadAndInstallUpdate(release: ReleaseUpdateInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            hudState.value = hudState.value.copy(
                updateStatus = "Allow 'Install unknown apps' then tap Install again"
            )
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            return
        }

        hudState.value = hudState.value.copy(
            updateStatus = "Downloading ${release.tagName}...",
            updateDownloadProgress = 0.02f
        )

        lifecycleScope.launch {
            val result = GitHubReleaseUpdater.downloadUpdateApk(
                context = this@MainActivity,
                release = release,
                onProgress = { progress ->
                    runOnUiThread {
                        hudState.value = hudState.value.copy(updateDownloadProgress = progress)
                    }
                }
            )
            result.onSuccess { apkFile ->
                hudState.value = hudState.value.copy(
                    updateStatus = "Opening installer...",
                    updateDownloadProgress = null
                )
                runCatching {
                    startActivity(GitHubReleaseUpdater.buildInstallIntent(this@MainActivity, apkFile))
                }.onFailure { err ->
                    hudState.value = hudState.value.copy(
                        updateStatus = "Install launch failed: ${err.message?.take(36)}"
                    )
                }
            }.onFailure { err ->
                hudState.value = hudState.value.copy(
                    updateStatus = "Download failed: ${err.message?.take(36)}",
                    updateDownloadProgress = null
                )
            }
        }
    }
}
