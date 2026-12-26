package com.kilnod.keepyuppyxr.xr

import android.content.Context
import android.util.Log
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.HandSide as XrHandSide
import androidx.xr.arcore.Plane
import androidx.xr.arcore.PlaneLabel
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.PlaneTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.scene
import com.kilnod.keepyuppyxr.game.Balloon
import com.kilnod.keepyuppyxr.game.BalloonColor
import com.kilnod.keepyuppyxr.game.BalloonLifecycle
import com.kilnod.keepyuppyxr.game.BalloonPhysicsEngine
import com.kilnod.keepyuppyxr.game.DropEffectMode
import com.kilnod.keepyuppyxr.game.GameEvent
import com.kilnod.keepyuppyxr.game.HandSide
import com.kilnod.keepyuppyxr.game.HandSnapshot
import com.kilnod.keepyuppyxr.game.Quat
import com.kilnod.keepyuppyxr.game.RoomPlane
import com.kilnod.keepyuppyxr.game.RoomPlaneKind
import com.kilnod.keepyuppyxr.game.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.file.Paths
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min

data class XrRuntimeSnapshot(
    val xrReady: Boolean,
    val statusLine: String,
    val handTrackingActive: Boolean,
    val floorDetected: Boolean,
    val offscreenCueActive: Boolean,
    val offscreenCueUrgent: Boolean
)

private class BalloonVisualNode(
    val balloonEntity: GltfModelEntity,
    val stringEntity: GltfModelEntity?,
    val floorSafeRing: GltfModelEntity?,
    val floorDangerRing: GltfModelEntity?
) {
    fun dispose() {
        listOfNotNull(balloonEntity, stringEntity, floorSafeRing, floorDangerRing).forEach { e ->
            runCatching {
                if (!e.isDisposed) {
                    e.parent = null
                }
            }
        }
    }
}

private class HandKinematicsState(val side: HandSide) {
    var lastPalmPos: Vec3? = null
    var smoothedVelocity: Vec3 = Vec3.ZERO
    var wasPinching: Boolean = false
    var pinchSpawnCooldown: Float = 0f
}

/**
 * Orchestrates Jetpack SceneCore 3D entities, ARCore for Jetpack XR perception
 * (head pose, 26-joint hand tracking, real-world floor/wall/table planes),
 * SpatialSoundPool audio, and the 60Hz BalloonPhysicsEngine loop.
 */
class XrGameController(
    private val context: Context,
    private val session: Session?,
    private val scope: CoroutineScope,
    private val onStateChanged: (BalloonPhysicsEngine, XrRuntimeSnapshot) -> Unit
) {
    companion object {
        private const val TAG = "XrGameController"
        private const val FRAME_MS = 16L
        private const val PINCH_THRESHOLD_METERS = 0.036f
        private const val PINCH_RELEASE_METERS = 0.058f
    }

    val engine = BalloonPhysicsEngine()

    private val soundManager = SpatialSoundManager(context, session)
    private val balloonModels = mutableMapOf<BalloonColor, GltfModel>()
    private val shardModels = mutableMapOf<BalloonColor, GltfModel>()
    private var stringModel: GltfModel? = null
    private var floorRingSafeModel: GltfModel? = null
    private var floorRingDangerModel: GltfModel? = null
    private var waftRingModel: GltfModel? = null
    private var handHaloModel: GltfModel? = null
    private var arrowNormalModel: GltfModel? = null
    private var arrowUrgentModel: GltfModel? = null

    private val balloonVisuals = mutableMapOf<Int, BalloonVisualNode>()
    private val shardVisuals = mutableMapOf<Int, GltfModelEntity>()
    private val waftVisuals = mutableMapOf<Int, GltfModelEntity>()

    private var leftHandHalo: GltfModelEntity? = null
    private var rightHandHalo: GltfModelEntity? = null
    private var offscreenArrowNormal: GltfModelEntity? = null
    private var offscreenArrowUrgent: GltfModelEntity? = null

    private var arDevice: ArDevice? = null
    private var leftHand: Hand? = null
    private var rightHand: Hand? = null
    private var primaryHandSide: HandSide = HandSide.RIGHT

    private val leftKinematics = HandKinematicsState(HandSide.LEFT)
    private val rightKinematics = HandKinematicsState(HandSide.RIGHT)

    private var planesJob: Job? = null
    private var loopJob: Job? = null
    private var xrReady = false
    private var statusLine = "Loading 3D balloons..."
    private var handTrackingActive = false

    fun start() {
        val xrSession = session
        if (xrSession == null) {
            statusLine = "2D Preview Mode (launch on XREAL AURA / Android XR for 3D space)"
            val (_, events) = engine.releaseNewBalloon(waitingForFirstTouch = true)
            handleEvents(events)
            notifyHud()
            startSimulationLoop()
            return
        }

        scope.launch {
            configureFullSpaceAndHud(xrSession)
            configurePerception(xrSession)
            preloadModels(xrSession)
            createPersistentCueEntities(xrSession)

            xrReady = true
            statusLine = "XREAL AURA Full Space Ready — Swat or Waft!"

            if (engine.balloons.isEmpty()) {
                val (_, events) = engine.releaseNewBalloon(waitingForFirstTouch = true)
                handleEvents(events)
            }
            notifyHud()
            startSimulationLoop()
        }
    }

    fun reconfigurePermissions() {
        val xrSession = session ?: return
        scope.launch {
            configurePerception(xrSession)
            notifyHud()
        }
    }

    fun releaseNewBalloon() {
        val (balloon, events) = engine.releaseNewBalloon(waitingForFirstTouch = false)
        if (balloon != null) {
            ensureBalloonVisual(balloon)
            handleEvents(events)
        }
        notifyHud()
    }

    fun cycleDropMode() {
        val modes = DropEffectMode.entries
        val next = modes[(engine.dropEffectMode.ordinal + 1) % modes.size]
        engine.dropEffectMode = next
        notifyHud()
    }

    fun recalibrateFloor() {
        engine.calibrateFloorFromHead()
        notifyHud()
    }

    fun resetRound() {
        clearAllDynamicVisuals()
        val events = engine.resetRound()
        engine.balloons.forEach { ensureBalloonVisual(it) }
        handleEvents(events)
        notifyHud()
    }

    fun dispose() {
        loopJob?.cancel()
        planesJob?.cancel()
        clearAllDynamicVisuals()
        listOfNotNull(
            leftHandHalo,
            rightHandHalo,
            offscreenArrowNormal,
            offscreenArrowUrgent
        ).forEach { e ->
            runCatching {
                if (!e.isDisposed) {
                    e.parent = null
                }
            }
        }
        soundManager.release()
    }

    private fun configureFullSpaceAndHud(xrSession: Session) {
        runCatching {
            xrSession.scene.requestFullSpace()
        }
        // Keep full optical see-through / passthrough so the game lives directly in your real room
        runCatching {
            xrSession.scene.spatialEnvironment.preferredPassthroughOpacity = 1.0f
        }
        // Size & place the floating HUD panel cleanly off to the left so center 70° FOV is wide open
        runCatching {
            val panel = xrSession.scene.mainPanelEntity
            panel.sizeInPixels = IntSize2d(760, 620)
            panel.cornerRadius = 0.035f
            panel.setPose(
                Pose(
                    Vector3(-0.78f, -0.06f, -1.25f),
                    Quaternion.fromEulerAngles(0f, 22f, 0f)
                )
            )
            panel.addComponent(MovableComponent.createSystemMovable(xrSession))
        }.onFailure { err ->
            Log.w(TAG, "Optional HUD placement skipped: ${err.message}")
        }
    }

    private fun configurePerception(xrSession: Session) {
        // Determine secondary hand so off-hand pinch can release new balloons without conflicting with system gestures
        runCatching {
            val side = Hand.getPrimaryHandSide(context.contentResolver)
            primaryHandSide = if (side == XrHandSide.LEFT) HandSide.LEFT else HandSide.RIGHT
        }

        // Attempt full perception config (head + both hands + horizontal/vertical planes);
        // fall back progressively if any individual permission or feature is unavailable.
        val configs = listOf(
            Config.Builder(xrSession.config)
                .setDeviceTracking(DeviceTrackingMode.SPATIAL)
                .setHandTracking(HandTrackingMode.BOTH)
                .setPlaneTracking(PlaneTrackingMode.HORIZONTAL_AND_VERTICAL)
                .build(),
            Config.Builder(xrSession.config)
                .setDeviceTracking(DeviceTrackingMode.SPATIAL)
                .setHandTracking(HandTrackingMode.BOTH)
                .build(),
            Config.Builder(xrSession.config)
                .setDeviceTracking(DeviceTrackingMode.SPATIAL)
                .setPlaneTracking(PlaneTrackingMode.HORIZONTAL_AND_VERTICAL)
                .build(),
            Config.Builder(xrSession.config)
                .setDeviceTracking(DeviceTrackingMode.SPATIAL)
                .build()
        )

        for (cfg in configs) {
            val configured = runCatching {
                xrSession.configure(cfg) is SessionConfigureSuccess
            }.getOrDefault(false)
            if (configured) {
                Log.i(
                    TAG,
                    "Configured XR session: device=${cfg.deviceTracking}, hands=${cfg.handTracking}, planes=${cfg.planeTracking}"
                )
                break
            }
        }

        runCatching { arDevice = ArDevice.getInstance(xrSession) }
        runCatching { leftHand = Hand.left(xrSession) }
        runCatching { rightHand = Hand.right(xrSession) }

        planesJob?.cancel()
        planesJob = scope.launch {
            runCatching {
                Plane.subscribe(xrSession).collect { planes ->
                    val mapped = planes.mapNotNull { plane -> mapRoomPlane(xrSession, plane) }
                    engine.updateRoomPlanes(mapped)
                }
            }.onFailure { err ->
                Log.w(TAG, "Plane subscription unavailable: ${err.message}")
            }
        }
    }

    private suspend fun preloadModels(xrSession: Session) {
        for (color in BalloonColor.entries) {
            runCatching {
                balloonModels[color] = GltfModel.create(xrSession, Paths.get("models", "balloon_${color.assetName}.glb"))
            }.onFailure { Log.e(TAG, "Failed loading balloon_${color.assetName}.glb", it) }

            runCatching {
                shardModels[color] = GltfModel.create(xrSession, Paths.get("models", "shard_${color.assetName}.glb"))
            }.onFailure { Log.e(TAG, "Failed loading shard_${color.assetName}.glb", it) }
        }
        stringModel = runCatching { GltfModel.create(xrSession, Paths.get("models", "balloon_string.glb")) }.getOrNull()
        floorRingSafeModel = runCatching { GltfModel.create(xrSession, Paths.get("models", "floor_ring.glb")) }.getOrNull()
        floorRingDangerModel = runCatching { GltfModel.create(xrSession, Paths.get("models", "floor_ring_danger.glb")) }.getOrNull()
        waftRingModel = runCatching { GltfModel.create(xrSession, Paths.get("models", "waft_ring.glb")) }.getOrNull()
        handHaloModel = runCatching { GltfModel.create(xrSession, Paths.get("models", "hand_halo.glb")) }.getOrNull()
        arrowNormalModel = runCatching { GltfModel.create(xrSession, Paths.get("models", "offscreen_arrow.glb")) }.getOrNull()
        arrowUrgentModel = runCatching { GltfModel.create(xrSession, Paths.get("models", "offscreen_arrow_urgent.glb")) }.getOrNull()
    }

    private fun createPersistentCueEntities(xrSession: Session) {
        if (!xrSession.scene.spatialCapabilities.contains(SpatialCapability.SPATIAL_3D_CONTENT)) return

        handHaloModel?.let { model ->
            leftHandHalo = GltfModelEntity.create(xrSession, model, Pose.Identity).apply {
                parent = xrSession.scene.activitySpace
                setEnabled(false)
            }
            rightHandHalo = GltfModelEntity.create(xrSession, model, Pose.Identity).apply {
                parent = xrSession.scene.activitySpace
                setEnabled(false)
            }
        }
        arrowNormalModel?.let { model ->
            offscreenArrowNormal = GltfModelEntity.create(xrSession, model, Pose.Identity).apply {
                parent = xrSession.scene.activitySpace
                setEnabled(false)
            }
        }
        arrowUrgentModel?.let { model ->
            offscreenArrowUrgent = GltfModelEntity.create(xrSession, model, Pose.Identity).apply {
                parent = xrSession.scene.activitySpace
                setEnabled(false)
            }
        }
    }

    private fun startSimulationLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            var lastNanos = System.nanoTime()
            var hudAccum = 0f

            while (isActive) {
                val now = System.nanoTime()
                val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0.004f, 0.045f)
                lastNanos = now

                val xrSession = session
                val hands = if (xrSession != null) {
                    updateHeadPoseFromAr(xrSession)
                    readHands(xrSession, dt)
                } else {
                    emptyList()
                }

                handTrackingActive = hands.any { it.isTracked }

                val events = engine.step(dt, hands)
                if (xrSession != null) {
                    syncAllEntities(xrSession, hands)
                }
                handleEvents(events)

                hudAccum += dt
                if (hudAccum >= 0.10f || events.isNotEmpty()) {
                    hudAccum = 0f
                    notifyHud()
                }

                delay(FRAME_MS)
            }
        }
    }

    private fun updateHeadPoseFromAr(xrSession: Session) {
        val state = arDevice?.state?.value ?: return
        if (state.trackingState != TrackingState.TRACKING) return
        val actPose = xrSession.scene.perceptionSpace.transformPoseTo(
            state.devicePose,
            xrSession.scene.activitySpace
        )
        engine.updateHeadPose(actPose.translation.toVec3(), actPose.rotation.toQuat())
    }

    private fun readHands(xrSession: Session, dt: Float): List<HandSnapshot> {
        val snapshots = mutableListOf<HandSnapshot>()
        readSingleHand(xrSession, leftHand, leftKinematics, dt)?.let { snapshots.add(it) }
        readSingleHand(xrSession, rightHand, rightKinematics, dt)?.let { snapshots.add(it) }
        return snapshots
    }

    private fun readSingleHand(
        xrSession: Session,
        hand: Hand?,
        kinematics: HandKinematicsState,
        dt: Float
    ): HandSnapshot? {
        if (kinematics.pinchSpawnCooldown > 0f) {
            kinematics.pinchSpawnCooldown = max(0f, kinematics.pinchSpawnCooldown - dt)
        }
        val state = hand?.state?.value ?: return null
        if (state.trackingState != TrackingState.TRACKING) {
            kinematics.lastPalmPos = null
            kinematics.wasPinching = false
            return null
        }

        val palmRaw = state.handJoints[HandJointType.PALM] ?: return null
        val palmPose = xrSession.scene.perceptionSpace.transformPoseTo(
            palmRaw,
            xrSession.scene.activitySpace
        )
        val palmPos = palmPose.translation.toVec3()

        // OpenXR hand joint convention: -Y (down) points out of the palm surface.
        // Flipping or taking palmPose.down gives the direction the open palm faces!
        val palmNormal = (palmPose.rotation * Vector3.Down).toVec3().normalized()

        val prev = kinematics.lastPalmPos
        if (prev != null) {
            val rawVel = (palmPos - prev) / dt
            // Exponential smoothing reduces joint-tracking jitter while keeping swat/waft snappy
            kinematics.smoothedVelocity = Vec3.lerp(kinematics.smoothedVelocity, rawVel, 0.42f)
        } else {
            kinematics.smoothedVelocity = Vec3.ZERO
        }
        kinematics.lastPalmPos = palmPos

        val colliderTypes = listOf(
            HandJointType.PALM,
            HandJointType.WRIST,
            HandJointType.THUMB_TIP,
            HandJointType.INDEX_PROXIMAL,
            HandJointType.INDEX_TIP,
            HandJointType.MIDDLE_PROXIMAL,
            HandJointType.MIDDLE_TIP,
            HandJointType.RING_TIP,
            HandJointType.LITTLE_TIP
        )
        val jointPoints = colliderTypes.mapNotNull { joint ->
            state.handJoints[joint]?.let { rawPose ->
                xrSession.scene.perceptionSpace.transformPoseTo(
                    rawPose,
                    xrSession.scene.activitySpace
                ).translation.toVec3()
            }
        }
        // Include a dorsal (back-of-hand) point so backhand swats & top-of-hand bounces feel exact
        val points = (jointPoints + (palmPos - palmNormal * 0.032f)).ifEmpty { listOf(palmPos) }

        // Secondary-hand pinch gesture -> hands-free "+ Release New Balloon"!
        if (kinematics.side != primaryHandSide) {
            val thumbRaw = state.handJoints[HandJointType.THUMB_TIP]
            val indexRaw = state.handJoints[HandJointType.INDEX_TIP]
            if (thumbRaw != null && indexRaw != null) {
                val thumbPos = xrSession.scene.perceptionSpace.transformPoseTo(
                    thumbRaw,
                    xrSession.scene.activitySpace
                ).translation.toVec3()
                val indexPos = xrSession.scene.perceptionSpace.transformPoseTo(
                    indexRaw,
                    xrSession.scene.activitySpace
                ).translation.toVec3()
                val pinchDist = (thumbPos - indexPos).length()
                if (!kinematics.wasPinching && pinchDist < PINCH_THRESHOLD_METERS && kinematics.pinchSpawnCooldown <= 0f) {
                    kinematics.wasPinching = true
                    kinematics.pinchSpawnCooldown = 1.25f
                    releaseNewBalloon()
                } else if (kinematics.wasPinching && pinchDist > PINCH_RELEASE_METERS) {
                    kinematics.wasPinching = false
                }
            }
        }

        return HandSnapshot(
            side = kinematics.side,
            palmPosition = palmPos,
            palmNormal = palmNormal,
            velocity = kinematics.smoothedVelocity,
            speed = kinematics.smoothedVelocity.length(),
            colliderPoints = points,
            isTracked = true
        )
    }

    private fun mapRoomPlane(xrSession: Session, plane: Plane): RoomPlane? {
        val state = plane.state.value
        if (state.trackingState != TrackingState.TRACKING) return null
        val kind = when (state.label) {
            PlaneLabel.FLOOR -> RoomPlaneKind.FLOOR
            PlaneLabel.CEILING -> RoomPlaneKind.CEILING
            PlaneLabel.WALL -> RoomPlaneKind.WALL
            PlaneLabel.TABLE -> RoomPlaneKind.TABLE
            else -> return null
        }
        val actPose = xrSession.scene.perceptionSpace.transformPoseTo(
            state.centerPose,
            xrSession.scene.activitySpace
        )
        // ARCore plane normal points along local +Y
        val normal = (actPose.rotation * Vector3.Up).toVec3().normalized()
        return RoomPlane(
            id = plane.hashCode().toString(),
            kind = kind,
            center = actPose.translation.toVec3(),
            normal = normal,
            halfWidth = max(0.25f, state.extents.width * 0.5f),
            halfDepth = max(0.25f, state.extents.height * 0.5f)
        )
    }

    private fun syncAllEntities(xrSession: Session, hands: List<HandSnapshot>) {
        if (!xrSession.scene.spatialCapabilities.contains(SpatialCapability.SPATIAL_3D_CONTENT)) return

        // 1. Balloons, strings, and floor shadow warning rings
        val liveBalloonIds = engine.balloons.map { it.id }.toSet()
        val staleBalloons = balloonVisuals.keys.filter { it !in liveBalloonIds }
        for (id in staleBalloons) {
            balloonVisuals.remove(id)?.dispose()
        }

        for (balloon in engine.balloons) {
            val node = ensureBalloonVisual(balloon) ?: continue
            val rot = balloon.orientation
            node.balloonEntity.setPose(
                Pose(balloon.position.toVector3(), rot.toQuaternion())
            )

            // Volume-preserving 3D directional squash-and-stretch along the exact impact axis!
            val squash = balloon.squashAmount.coerceIn(-0.30f, 0.25f)
            val axis = balloon.squashAxisLocal
            val sx = balloon.scale * (1f + squash * (1.5f * axis.x * axis.x - 0.5f))
            val sy = balloon.scale * (1f + squash * (1.5f * axis.y * axis.y - 0.5f))
            val sz = balloon.scale * (1f + squash * (1.5f * axis.z * axis.z - 0.5f))
            node.balloonEntity.setScale(Vector3(sx, sy, sz))

            // Trailing ribbon string hangs below the rotated knot at y = -0.222 * sy
            node.stringEntity?.let { strEnt ->
                val isDeflating = balloon.lifecycle == BalloonLifecycle.DEFLATING
                strEnt.setEnabled(!isDeflating && balloon.scale > 0.35f)
                if (!isDeflating) {
                    val knotOffset = rot.rotate(Vec3(0f, -0.222f * sy, 0f))
                    val strPos = balloon.position + knotOffset
                    val strRot = Quat.fromEulerYXZ(0f, balloon.stringTiltX, balloon.stringTiltZ)
                    strEnt.setPose(Pose(strPos.toVector3(), strRot.toQuaternion()))
                    strEnt.setScale(balloon.scale)
                }
            }

            // Floor warning ring projected directly below balloon on the detected floor
            val heightAboveFloor = max(0f, balloon.position.y - balloon.radius - engine.floorY)
            val inDanger = heightAboveFloor < BalloonPhysicsEngine.URGENT_HEIGHT_ABOVE_FLOOR &&
                balloon.lifecycle == BalloonLifecycle.FLOATING &&
                !balloon.waitingForFirstTouch
            val ringPos = Vector3(balloon.position.x, engine.floorY + 0.015f, balloon.position.z)
            val ringScale = (1.35f - (heightAboveFloor / 2.2f) * 0.65f).coerceIn(0.65f, 1.35f) * balloon.scale
            val ringAlpha = (0.95f - heightAboveFloor * 0.28f).coerceIn(0.22f, 0.92f)
            val showFloor = balloon.lifecycle != BalloonLifecycle.DEFLATING

            node.floorSafeRing?.let { ring ->
                ring.setEnabled(showFloor && !inDanger)
                if (showFloor && !inDanger) {
                    ring.setPose(Pose(ringPos, Quaternion.Identity))
                    ring.setScale(ringScale)
                    ring.setAlpha(ringAlpha)
                }
            }
            node.floorDangerRing?.let { ring ->
                ring.setEnabled(showFloor && inDanger)
                if (showFloor && inDanger) {
                    ring.setPose(Pose(ringPos, Quaternion.Identity))
                    ring.setScale(ringScale * 1.08f)
                    ring.setAlpha(0.95f)
                }
            }
        }

        // 2. Pop confetti shards
        val liveShardIds = engine.confettiShards.map { it.id }.toSet()
        shardVisuals.keys.filter { it !in liveShardIds }.forEach { id ->
            shardVisuals.remove(id)?.let { e ->
                runCatching {
                    if (!e.isDisposed) {
                        e.parent = null
                    }
                }
            }
        }
        for (shard in engine.confettiShards) {
            val model = shardModels[shard.color] ?: continue
            val entity = shardVisuals.getOrPut(shard.id) {
                GltfModelEntity.create(xrSession, model, Pose.Identity).apply {
                    parent = xrSession.scene.activitySpace
                }
            }
            entity.setPose(Pose(shard.position.toVector3(), shard.rotation.toQuaternion()))
            val lifeFrac = (shard.ageSeconds / shard.maxLifetime).coerceIn(0f, 1f)
            entity.setAlpha((1f - lifeFrac * lifeFrac).coerceIn(0.05f, 1f))
        }

        // 3. Directional 3D waft air-puff rings
        val liveWaftIds = engine.waftEffects.map { it.id }.toSet()
        waftVisuals.keys.filter { it !in liveWaftIds }.forEach { id ->
            waftVisuals.remove(id)?.let { e ->
                runCatching {
                    if (!e.isDisposed) {
                        e.parent = null
                    }
                }
            }
        }
        waftRingModel?.let { model ->
            for (waft in engine.waftEffects) {
                val entity = waftVisuals.getOrPut(waft.id) {
                    GltfModelEntity.create(xrSession, model, Pose.Identity).apply {
                        parent = xrSession.scene.activitySpace
                    }
                }
                val ringRot = Quat.fromToRotation(Vec3.UP, waft.direction)
                entity.setPose(Pose(waft.position.toVector3(), ringRot.toQuaternion()))
                entity.setScale(waft.scale)
                val lifeFrac = (waft.ageSeconds / waft.maxLifetime).coerceIn(0f, 1f)
                entity.setAlpha((1f - lifeFrac).coerceIn(0.02f, 0.78f))
            }
        }

        // 4. Subtle hand palm halos
        val leftSnap = hands.firstOrNull { it.side == HandSide.LEFT && it.isTracked }
        val rightSnap = hands.firstOrNull { it.side == HandSide.RIGHT && it.isTracked }
        syncHandHalo(leftHandHalo, leftSnap)
        syncHandHalo(rightHandHalo, rightSnap)

        // 5. Off-screen 70° FOV directional chevron cue
        val cue = engine.activeFovCue
        if (cue == null) {
            offscreenArrowNormal?.setEnabled(false)
            offscreenArrowUrgent?.setEnabled(false)
        } else {
            val pose = Pose(cue.worldPosition.toVector3(), cue.worldRotation.toQuaternion())
            offscreenArrowNormal?.let { arrow ->
                arrow.setEnabled(!cue.urgent)
                if (!cue.urgent) {
                    arrow.setPose(pose)
                    arrow.setScale(cue.pulseScale)
                }
            }
            offscreenArrowUrgent?.let { arrow ->
                arrow.setEnabled(cue.urgent)
                if (cue.urgent) {
                    arrow.setPose(pose)
                    arrow.setScale(cue.pulseScale * 1.15f)
                }
            }
        }
    }

    private fun syncHandHalo(halo: GltfModelEntity?, snap: HandSnapshot?) {
        if (halo == null || halo.isDisposed) return
        if (snap == null) {
            halo.setEnabled(false)
            return
        }
        halo.setEnabled(true)
        val rot = Quat.fromToRotation(Vec3.UP, snap.palmNormal)
        halo.setPose(Pose((snap.palmPosition + snap.palmNormal * 0.02f).toVector3(), rot.toQuaternion()))
        val boost = min(1.35f, 0.92f + snap.speed * 0.25f)
        halo.setScale(boost)
    }

    private fun ensureBalloonVisual(balloon: Balloon): BalloonVisualNode? {
        balloonVisuals[balloon.id]?.let { return it }
        val xrSession = session ?: return null
        if (!xrSession.scene.spatialCapabilities.contains(SpatialCapability.SPATIAL_3D_CONTENT)) return null
        val model = balloonModels[balloon.color] ?: return null

        val balloonEntity = GltfModelEntity.create(
            xrSession,
            model,
            Pose(balloon.position.toVector3(), Quaternion.Identity)
        ).apply {
            parent = xrSession.scene.activitySpace
            // Allow gaze+pinch and XREAL AURA puck trackpad clicks from any 3D angle!
            val interactable = InteractableComponent.create(xrSession) { inputEvent ->
                if (inputEvent.action == InputEvent.Action.DOWN) {
                    val hitPos = inputEvent.hitInfoList.firstOrNull()?.hitPosition?.toVec3()
                    val rayDir = inputEvent.direction.toVec3()
                    val tapEvents = engine.tapBalloon(
                        balloonId = balloon.id,
                        hitPosition = hitPos,
                        rayDirection = rayDir
                    )
                    handleEvents(tapEvents)
                }
            }
            addComponent(interactable)
        }

        val strEntity = stringModel?.let { m ->
            GltfModelEntity.create(xrSession, m, Pose.Identity).apply {
                parent = xrSession.scene.activitySpace
            }
        }
        val safeRing = floorRingSafeModel?.let { m ->
            GltfModelEntity.create(xrSession, m, Pose.Identity).apply {
                parent = xrSession.scene.activitySpace
                setEnabled(false)
            }
        }
        val dangerRing = floorRingDangerModel?.let { m ->
            GltfModelEntity.create(xrSession, m, Pose.Identity).apply {
                parent = xrSession.scene.activitySpace
                setEnabled(false)
            }
        }

        val node = BalloonVisualNode(balloonEntity, strEntity, safeRing, dangerRing)
        balloonVisuals[balloon.id] = node
        return node
    }

    private fun handleEvents(events: List<GameEvent>) {
        for (event in events) {
            when (event) {
                is GameEvent.BalloonSpawned -> {
                    val ent = balloonVisuals[event.balloonId]?.balloonEntity
                    if (ent != null) {
                        soundManager.playAtEntity(SoundCue.SPAWN, ent, volume = 0.85f)
                    } else {
                        soundManager.playAtPosition(SoundCue.SPAWN, event.position, volume = 0.85f)
                    }
                }

                is GameEvent.BalloonSwatted -> {
                    val cue = if (event.hardHit) SoundCue.BAP_HARD else SoundCue.BAP_SOFT
                    val ent = balloonVisuals[event.balloonId]?.balloonEntity
                    if (ent != null) {
                        soundManager.playAtEntity(cue, ent, volume = 1.0f, rate = event.pitchScale)
                    } else {
                        soundManager.playAtPosition(cue, event.position, volume = 1.0f, rate = event.pitchScale)
                    }
                }

                is GameEvent.BalloonWafted -> {
                    soundManager.playAtPosition(
                        SoundCue.WAFT_WHOOSH,
                        event.waftOrigin,
                        volume = (0.45f + event.strength * 0.45f).coerceIn(0.35f, 0.9f),
                        rate = 0.92f + event.strength * 0.25f
                    )
                }

                is GameEvent.BalloonBouncedSurface -> {
                    soundManager.playAtPosition(SoundCue.WALL_BOOP, event.position, volume = 0.55f)
                }

                is GameEvent.BalloonPopped -> {
                    soundManager.playAtPosition(SoundCue.POP, event.position, volume = 1.0f)
                }

                is GameEvent.BalloonDeflating -> {
                    // Attach deflation sound directly to the zipping balloon entity so the audio flies across the room!
                    val ent = balloonVisuals[event.balloonId]?.balloonEntity
                    if (ent != null) {
                        soundManager.playAtEntity(SoundCue.DEFLATE, ent, volume = 1.0f)
                    } else {
                        soundManager.playAtPosition(SoundCue.DEFLATE, event.position, volume = 1.0f)
                    }
                }

                is GameEvent.BalloonOffscreenPing -> {
                    val ent = balloonVisuals[event.balloonId]?.balloonEntity
                    val rate = if (event.urgent) 1.28f else 0.96f
                    val vol = if (event.urgent) 0.82f else 0.50f
                    if (ent != null) {
                        soundManager.playAtEntity(SoundCue.OFFSCREEN_PING, ent, volume = vol, rate = rate)
                    } else {
                        soundManager.playAtPosition(SoundCue.OFFSCREEN_PING, event.position, volume = vol, rate = rate)
                    }
                }
            }
        }
    }

    private fun clearAllDynamicVisuals() {
        balloonVisuals.values.forEach { it.dispose() }
        balloonVisuals.clear()
        shardVisuals.values.forEach { e ->
            runCatching {
                if (!e.isDisposed) {
                    e.parent = null
                }
            }
        }
        shardVisuals.clear()
        waftVisuals.values.forEach { e ->
            runCatching {
                if (!e.isDisposed) {
                    e.parent = null
                }
            }
        }
        waftVisuals.clear()
    }

    private fun notifyHud() {
        val cue = engine.activeFovCue
        onStateChanged(
            engine,
            XrRuntimeSnapshot(
                xrReady = xrReady,
                statusLine = statusLine,
                handTrackingActive = handTrackingActive,
                floorDetected = engine.hasDetectedFloor,
                offscreenCueActive = cue != null,
                offscreenCueUrgent = cue?.urgent == true
            )
        )
    }

    private fun Vec3.toVector3() = Vector3(x, y, z)
    private fun Vector3.toVec3() = Vec3(x, y, z)
    private fun Quat.toQuaternion() = Quaternion(x, y, z, w)
    private fun Quaternion.toQuat() = Quat(x, y, z, w)
}
