package com.kilnod.keepyuppyxr.game

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure-Kotlin 3D balloon physics & Keepy Uppy simulation engine tuned for XREAL AURA.
 *
 * Realistic 3D aerodynamics & collision model:
 * - Buoyancy-countered effective gravity + quadratic/linear air drag -> ~0.95 m/s floaty descent.
 * - Full 3D ellipsoid collision from ANY angle (bottom, side, diagonal, or top spike) using
 *   true elastic normal restitution, tangential latex friction, and positional separation.
 * - Real 3D angular velocity (`orientation` + `angularVelocity`): glancing swats induce spin,
 *   spin curves flight via the Magnus effect, and the knot-heavy bottom exerts a realistic
 *   buoyancy-offset self-righting pendulum torque.
 * - Directional 3D squash-and-stretch compressed along the exact contact normal.
 * - All-angle 3D air wafting: pushing air with an open palm from any direction (upward,
 *   sideways, downward) or fanning beneath the balloon smoothly buoys/steers it on an air gust.
 * - Real-world room floor, ceiling, table, and wall bounces with spin & restitution.
 * - Joyful drop effects (confetti POP burst or chaotic corkscrew DEFLATE) + 70° FOV cues.
 */
class BalloonPhysicsEngine(
    private val random: Random = Random.Default
) {
    companion object {
        const val MAX_ACTIVE_BALLOONS = 6
        const val DEFAULT_BALLOON_RADIUS = 0.165f
        const val DEFAULT_BALLOON_VERTICAL_RADIUS = 0.185f

        // Realistic party-balloon aerodynamics (air-filled latex with added-mass air drag)
        const val EFFECTIVE_GRAVITY = 1.08f         // m/s^2 (gentle buoyancy-countered fall)
        const val QUADRATIC_DRAG = 1.15f            // strong quadratic drag -> ~0.97 m/s terminal fall
        const val LINEAR_DRAG = 0.42f               // viscous air damping
        const val MAGNUS_COEFF = 0.055f             // subtle real curve from spin (omega x v)
        const val MAX_SPEED = 5.4f                  // cap on hard spikes/slaps

        // Rigid/soft-body latex contact & spin dynamics
        const val HAND_RESTITUTION = 0.74f          // lively elastic latex membrane bounce
        const val HAND_SURFACE_FRICTION = 0.34f     // tangential grip transferring slide + spin
        const val SPIN_COUPLING = 28.0f             // angular impulse from tangential brush
        const val MAX_ANGULAR_SPEED = 14.0f         // rad/s cap
        const val BUOYANCY_RIGHTING_TORQUE = 6.2f   // knot-down restoring pendulum torque
        const val ANGULAR_DRAG = 2.6f               // air damping on balloon tumble/spin
        const val SURFACE_RESTITUTION = 0.68f       // elastic bounce off tables, walls, ceiling
        const val SURFACE_FRICTION = 0.22f

        // Room & safety bounds (soft tether keeps balloons playable in Aura's 70° FOV)
        const val DEFAULT_FLOOR_OFFSET = 1.48f
        const val SOFT_ROOM_RADIUS = 2.45f
        const val SOFT_CEILING_HEIGHT = 2.65f

        // Hand collision & all-angle 3D wafting parameters
        const val HAND_COLLIDER_RADIUS = 0.062f
        const val WAFT_MIN_DIST = 0.14f
        const val WAFT_MAX_DIST = 0.86f
        const val WAFT_CONE_MIN_DOT = 0.40f
        const val WAFT_MIN_HAND_SPEED = 0.34f
        const val UNDER_WAFT_MIN_GAP = 0.07f
        const val UNDER_WAFT_MAX_GAP = 0.80f
        const val UNDER_WAFT_HORIZ_RADIUS = 0.48f

        // XREAL AURA 70° diagonal FOV comfort window (~56° H x ~36° V)
        const val VISIBLE_HALF_YAW_RAD = 0.45f
        const val VISIBLE_HALF_PITCH_RAD = 0.28f
        const val CUE_DISTANCE_METERS = 0.88f
        const val CUE_EDGE_YAW_RAD = 0.36f
        const val CUE_EDGE_PITCH_RAD = 0.22f
        const val URGENT_HEIGHT_ABOVE_FLOOR = 0.62f
    }

    val balloons: MutableList<Balloon> = mutableListOf()
    val confettiShards: MutableList<ConfettiShard> = mutableListOf()
    val waftEffects: MutableList<WaftEffect> = mutableListOf()

    var dropEffectMode: DropEffectMode = DropEffectMode.MIX
    var floorY: Float = -DEFAULT_FLOOR_OFFSET
    var ceilingY: Float = floorY + SOFT_CEILING_HEIGHT
    var hasDetectedFloor: Boolean = false
    var playCenterXZ: Vec3 = Vec3.ZERO

    var headPosition: Vec3 = Vec3(0f, 0f, 0f)
        private set
    var headRotation: Quat = Quat.IDENTITY
        private set

    var activeFovCue: FovCue? = null
        private set

    var stats: GameStats = GameStats()
        private set

    private var nextId = 1
    private var colorCursor = 0
    private var simTime = 0f
    private var dropCounter = 0
    private var roomPlanes: List<RoomPlane> = emptyList()
    private var hasInitializedCenter = false

    fun updateHeadPose(position: Vec3, rotation: Quat) {
        headPosition = position
        headRotation = rotation.normalized()
        if (!hasInitializedCenter) {
            playCenterXZ = Vec3(position.x, 0f, position.z)
            if (!hasDetectedFloor) {
                floorY = position.y - DEFAULT_FLOOR_OFFSET
                ceilingY = floorY + SOFT_CEILING_HEIGHT
            }
            hasInitializedCenter = true
        }
    }

    fun calibrateFloorFromHead(offsetMeters: Float = DEFAULT_FLOOR_OFFSET) {
        floorY = headPosition.y - offsetMeters
        ceilingY = floorY + SOFT_CEILING_HEIGHT
        hasDetectedFloor = false
        playCenterXZ = Vec3(headPosition.x, 0f, headPosition.z)
    }

    fun updateRoomPlanes(planes: List<RoomPlane>) {
        roomPlanes = planes
        val lowestFloor = planes
            .filter { it.kind == RoomPlaneKind.FLOOR }
            .minByOrNull { abs(it.center.y - (headPosition.y - DEFAULT_FLOOR_OFFSET)) }
        if (lowestFloor != null) {
            floorY = lowestFloor.center.y
            hasDetectedFloor = true
        }
        val detectedCeiling = planes
            .filter { it.kind == RoomPlaneKind.CEILING && it.center.y > floorY + 1.6f }
            .minByOrNull { it.center.y }
        ceilingY = detectedCeiling?.center?.y ?: (floorY + SOFT_CEILING_HEIGHT)
    }

    fun releaseNewBalloon(
        waitingForFirstTouch: Boolean = false,
        customPosition: Vec3? = null
    ): Pair<Balloon?, List<GameEvent>> {
        val floatingCount = balloons.count { it.lifecycle != BalloonLifecycle.DEFLATING }
        if (floatingCount >= MAX_ACTIVE_BALLOONS) {
            return null to emptyList()
        }

        val forwardRaw = headRotation.rotate(Vec3.FORWARD)
        val flatForward = Vec3(forwardRaw.x, 0f, forwardRaw.z).let {
            if (it.lengthSq() > 1e-4f) it.normalized() else Vec3.FORWARD
        }
        val right = flatForward.cross(Vec3.UP).normalized()
        val spread = if (floatingCount == 0) 0f else ((floatingCount % 3) - 1) * 0.24f

        val spawnPos = customPosition ?: Vec3(
            x = headPosition.x + flatForward.x * 1.18f + right.x * spread,
            y = max(floorY + 0.95f, headPosition.y + 0.08f),
            z = headPosition.z + flatForward.z * 1.18f + right.z * spread
        )

        val color = BalloonColor.byIndex(colorCursor++)
        val balloon = Balloon(
            id = nextId++,
            color = color,
            position = spawnPos,
            velocity = if (waitingForFirstTouch) Vec3.ZERO else Vec3(
                (random.nextFloat() - 0.5f) * 0.25f,
                0.75f,
                (random.nextFloat() - 0.5f) * 0.25f
            ),
            radius = DEFAULT_BALLOON_RADIUS,
            verticalRadius = DEFAULT_BALLOON_VERTICAL_RADIUS,
            lifecycle = BalloonLifecycle.INFLATING,
            scale = 0.18f,
            phaseSeed = random.nextFloat() * 100f,
            waitingForFirstTouch = waitingForFirstTouch
        )
        balloons.add(balloon)
        refreshStats()
        return balloon to listOf(GameEvent.BalloonSpawned(balloon.id, balloon.position))
    }

    /**
     * Directional 3D tap/pinch/puck impulse on a specific balloon.
     * When [hitPosition] is provided (from SceneCore InputEvent.HitInfo), the impulse pushes
     * realistically away from the struck surface point (top, side, or bottom) and adds spin!
     */
    fun tapBalloon(
        balloonId: Int,
        boostSpeed: Float = 2.35f,
        hitPosition: Vec3? = null,
        rayDirection: Vec3? = null
    ): List<GameEvent> {
        val balloon = balloons.firstOrNull {
            it.id == balloonId && it.lifecycle != BalloonLifecycle.DEFLATING
        } ?: return emptyList()

        balloon.waitingForFirstTouch = false

        val pushDir = when {
            hitPosition != null -> {
                val fromHit = (balloon.position - hitPosition).normalized()
                if (fromHit.lengthSq() > 1e-4f) {
                    val ray = rayDirection?.normalized() ?: Vec3.ZERO
                    (fromHit * 0.78f + ray * 0.22f).normalized()
                } else {
                    Vec3.UP
                }
            }
            rayDirection != null && rayDirection.lengthSq() > 1e-4f -> {
                (rayDirection.normalized() * 0.55f + Vec3.UP * 0.65f).normalized()
            }
            else -> Vec3.UP
        }

        val impulse = pushDir * boostSpeed
        balloon.velocity = (balloon.velocity * 0.35f + impulse).clampedMagnitude(MAX_SPEED)

        val localNormal = balloon.orientation.conjugate().rotate(pushDir).normalized()
        balloon.squashAxisLocal = if (localNormal.lengthSq() > 1e-4f) localNormal else Vec3.UP
        balloon.squashVelocity = -5.4f

        if (hitPosition != null) {
            val lever = hitPosition - balloon.position
            balloon.angularVelocity = (balloon.angularVelocity + lever.cross(impulse) * 10f)
                .clampedMagnitude(MAX_ANGULAR_SPEED)
        }
        balloon.hitCooldown = 0.12f

        incrementKeepUp()
        return listOf(
            GameEvent.BalloonSwatted(
                balloonId = balloon.id,
                position = balloon.position,
                hardHit = boostSpeed > 3.0f,
                pitchScale = 0.95f + random.nextFloat() * 0.14f
            )
        )
    }

    fun resetRound(): List<GameEvent> {
        balloons.clear()
        confettiShards.clear()
        waftEffects.clear()
        stats = stats.copy(
            activeBalloons = 0,
            currentKeepUps = 0,
            currentStreakSeconds = 0f,
            lastDropLabel = ""
        )
        val (_, events) = releaseNewBalloon(waitingForFirstTouch = true)
        return events
    }

    /**
     * Steps the entire 3D world forward by [dtSeconds].
     */
    fun step(dtSeconds: Float, hands: List<HandSnapshot>): List<GameEvent> {
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        simTime += dt
        val events = mutableListOf<GameEvent>()

        val toRemove = mutableListOf<Balloon>()
        for (balloon in balloons) {
            balloon.ageSeconds += dt
            if (balloon.hitCooldown > 0f) balloon.hitCooldown = max(0f, balloon.hitCooldown - dt)
            if (balloon.waftCooldown > 0f) balloon.waftCooldown = max(0f, balloon.waftCooldown - dt)

            when (balloon.lifecycle) {
                BalloonLifecycle.INFLATING -> {
                    balloon.scale = min(1f, balloon.scale + dt * 3.4f)
                    if (balloon.scale >= 1f) {
                        balloon.scale = 1f
                        balloon.lifecycle = BalloonLifecycle.FLOATING
                    }
                    stepFloatingBalloon(balloon, dt, hands, events, toRemove)
                }

                BalloonLifecycle.FLOATING -> {
                    stepFloatingBalloon(balloon, dt, hands, events, toRemove)
                }

                BalloonLifecycle.DEFLATING -> {
                    stepDeflatingBalloon(balloon, dt, toRemove)
                }
            }
        }
        balloons.removeAll(toRemove)

        resolveBalloonCollisions(events)
        stepConfettiShards(dt)
        stepWaftEffects(dt)

        val liveActive = balloons.any {
            it.lifecycle != BalloonLifecycle.DEFLATING && !it.waitingForFirstTouch
        }
        if (liveActive) {
            val nextStreak = stats.currentStreakSeconds + dt
            stats = stats.copy(
                currentStreakSeconds = nextStreak,
                bestStreakSeconds = max(stats.bestStreakSeconds, nextStreak)
            )
        }

        updateOffscreenFovCue(dt, events)
        refreshStats()
        return events
    }

    private fun stepFloatingBalloon(
        balloon: Balloon,
        dt: Float,
        hands: List<HandSnapshot>,
        events: MutableList<GameEvent>,
        toRemove: MutableList<Balloon>
    ) {
        if (balloon.waitingForFirstTouch) {
            val bobVelY = cos(simTime * 2.1f + balloon.phaseSeed) * 0.08f
            balloon.position = balloon.position + Vec3(0f, bobVelY * dt, 0f)
            val idleYaw = simTime * 0.28f + balloon.phaseSeed
            val idleTiltX = sin(simTime * 1.4f + balloon.phaseSeed) * 0.05f
            val idleTiltZ = cos(simTime * 1.1f + balloon.phaseSeed) * 0.05f
            balloon.orientation = Quat.fromEulerYXZ(idleYaw, idleTiltX, idleTiltZ)
            balloon.stringTiltX = idleTiltX * 1.4f
            balloon.stringTiltZ = idleTiltZ * 1.4f
            checkHandInteractions(balloon, dt, hands, events)
            return
        }

        balloon.airborneSeconds += dt

        // 1. Real 3D Aerodynamic Forces: effective gravity + quadratic/linear air drag + Magnus + flutter
        val speed = balloon.velocity.length()
        val dragAccel = if (speed > 1e-4f) {
            balloon.velocity * (-(QUADRATIC_DRAG * speed + LINEAR_DRAG))
        } else {
            Vec3.ZERO
        }

        // Magnus lift/curve from 3D spin (omega x v)
        val magnusAccel = balloon.angularVelocity.cross(balloon.velocity) * MAGNUS_COEFF

        // Subtle vortex-shedding flutter when descending through air
        val fallFactor = max(0f, -balloon.velocity.y)
        val flutterX = sin(simTime * 2.6f + balloon.phaseSeed) * (0.12f + 0.30f * fallFactor) +
            cos(simTime * 1.13f + balloon.phaseSeed * 1.7f) * 0.07f
        val flutterZ = cos(simTime * 2.3f + balloon.phaseSeed * 0.8f) * (0.12f + 0.30f * fallFactor) +
            sin(simTime * 0.97f + balloon.phaseSeed * 2.1f) * 0.07f

        // Gentle soft room tether so a stray spike never leaves the room
        val offsetXZ = Vec3(balloon.position.x - playCenterXZ.x, 0f, balloon.position.z - playCenterXZ.z)
        val distXZ = offsetXZ.length()
        val tetherAccel = if (distXZ > SOFT_ROOM_RADIUS) {
            val excess = distXZ - SOFT_ROOM_RADIUS
            offsetXZ.normalized() * (-excess * 2.2f)
        } else {
            Vec3.ZERO
        }

        val totalAccel = Vec3(
            dragAccel.x + magnusAccel.x + flutterX + tetherAccel.x,
            -EFFECTIVE_GRAVITY + dragAccel.y + magnusAccel.y,
            dragAccel.z + magnusAccel.z + flutterZ + tetherAccel.z
        )

        balloon.velocity = (balloon.velocity + totalAccel * dt).clampedMagnitude(MAX_SPEED)
        balloon.position = balloon.position + balloon.velocity * dt

        // 2. All-angle 3D hand collisions & directional air wafting
        checkHandInteractions(balloon, dt, hands, events)

        // 3. Ceiling elastic bounce (preserves tangential motion + spin)
        val effectiveVertR = currentVerticalExtent(balloon)
        val maxY = ceilingY - effectiveVertR
        if (balloon.position.y > maxY) {
            balloon.position = balloon.position.copy(y = maxY)
            if (balloon.velocity.y > 0.05f) {
                applySurfaceBounce(balloon, Vec3.DOWN, events)
            }
        }

        // 4. Detected real-world table & wall bounces
        resolveRoomPlaneCollisions(balloon, events)

        // 5. Floor drop check!
        val minY = floorY + effectiveVertR
        if (balloon.position.y <= minY) {
            balloon.position = balloon.position.copy(y = minY)
            triggerFloorDrop(balloon, events, toRemove)
            return
        }

        // 6. Real 3D Rotational Dynamics: knot-down buoyancy restoring torque + aerodynamic tilt + spin drag
        stepBalloonOrientation(balloon, dt)

        // 7. Damped harmonic elastic membrane squash-and-stretch
        val springForce = -82f * balloon.squashAmount - 10.5f * balloon.squashVelocity
        balloon.squashVelocity += springForce * dt
        balloon.squashAmount = (balloon.squashAmount + balloon.squashVelocity * dt).coerceIn(-0.32f, 0.28f)

        // 8. Trailing string pendulum lag
        val targetStringZ = (-balloon.velocity.x * 0.45f).coerceIn(-0.78f, 0.78f)
        val targetStringX = (balloon.velocity.z * 0.45f).coerceIn(-0.78f, 0.78f)
        val stringBlend = 1f - exp(-4.2f * dt)
        balloon.stringTiltX += (targetStringX - balloon.stringTiltX) * stringBlend
        balloon.stringTiltZ += (targetStringZ - balloon.stringTiltZ) * stringBlend
    }

    private fun currentVerticalExtent(balloon: Balloon): Float {
        val upWorld = balloon.orientation.rotate(Vec3.UP)
        val upY = abs(upWorld.y)
        val rx = balloon.radius * balloon.scale
        val ry = balloon.verticalRadius * balloon.scale
        return sqrt((ry * upY) * (ry * upY) + (rx * rx) * (1f - upY * upY))
    }

    private fun stepBalloonOrientation(balloon: Balloon, dt: Float) {
        val balloonUp = balloon.orientation.rotate(Vec3.UP)
        // Knot-heavy bottom pulls balloonUp back toward world +Y (buoyancy center > mass center)
        val restoringTorque = balloonUp.cross(Vec3.UP) * BUOYANCY_RIGHTING_TORQUE
        // Subtle aerodynamic weather-vane tilt leaning slightly into horizontal motion
        val aeroTiltTorque = Vec3(balloon.velocity.z, 0f, -balloon.velocity.x) * 0.42f

        val angularAccel = restoringTorque + aeroTiltTorque - balloon.angularVelocity * ANGULAR_DRAG
        balloon.angularVelocity = (balloon.angularVelocity + angularAccel * dt)
            .clampedMagnitude(MAX_ANGULAR_SPEED)

        val omegaMag = balloon.angularVelocity.length()
        if (omegaMag > 1e-4f) {
            val dq = Quat.fromAxisAngle(balloon.angularVelocity / omegaMag, omegaMag * dt)
            balloon.orientation = (dq * balloon.orientation).normalized()
        }
    }

    private fun checkHandInteractions(
        balloon: Balloon,
        dt: Float,
        hands: List<HandSnapshot>,
        events: MutableList<GameEvent>
    ) {
        val rx = balloon.radius * balloon.scale + HAND_COLLIDER_RADIUS
        val ry = balloon.verticalRadius * balloon.scale + HAND_COLLIDER_RADIUS
        val invOrient = balloon.orientation.conjugate()

        for (hand in hands) {
            if (!hand.isTracked) continue

            // --- A. True All-Angle 3D Ellipsoid Hand Collision (bottom, side, diagonal, or top!) ---
            var bestNormDistSq = 1.0f
            var bestLocalPoint: Vec3? = null
            var bestWorldPoint: Vec3? = null

            for (pt in hand.colliderPoints) {
                val localDelta = invOrient.rotate(pt - balloon.position)
                val nx = localDelta.x / rx
                val ny = localDelta.y / ry
                val nz = localDelta.z / rx
                val normSq = nx * nx + ny * ny + nz * nz
                if (normSq < bestNormDistSq) {
                    bestNormDistSq = normSq
                    bestLocalPoint = localDelta
                    bestWorldPoint = pt
                }
            }

            if (bestLocalPoint != null && bestWorldPoint != null) {
                balloon.waitingForFirstTouch = false

                // True outward ellipsoid normal pointing from hand contact point into balloon center
                val localNormal = Vec3(
                    -bestLocalPoint.x / (rx * rx),
                    -bestLocalPoint.y / (ry * ry),
                    -bestLocalPoint.z / (rx * rx)
                ).let { if (it.lengthSq() > 1e-6f) it.normalized() else Vec3.UP }
                val worldNormal = balloon.orientation.rotate(localNormal).normalized()

                // Positional separation along exact 3D contact normal so hand never clips through
                val normDist = sqrt(bestNormDistSq).coerceAtLeast(0.01f)
                val radialAlongNormal = (bestLocalPoint.length() / normDist).coerceAtLeast(balloon.radius)
                val penetration = ((1f - normDist) * radialAlongNormal).coerceAtLeast(0.005f)
                balloon.position = balloon.position + worldNormal * (penetration + 0.006f)

                // Relative velocity of balloon vs. moving hand
                val vRel = balloon.velocity - hand.velocity
                val vn = vRel.dot(worldNormal) // negative when approaching from ANY 3D direction!

                if (vn < 0f) {
                    // Authentic 3D elastic impulse along the exact surface normal (top spike goes down,
                    // side slap goes sideways, bottom bap goes up, static hand bounces elastically!)
                    val deltaVn = -(1f + HAND_RESTITUTION) * vn
                    val normalImpulse = worldNormal * deltaVn

                    // Tangential latex friction -> slices/curves & imparts real 3D spin!
                    val vTan = vRel - worldNormal * vn
                    val tanImpulse = vTan * (-HAND_SURFACE_FRICTION)

                    val totalDeltaV = normalImpulse + tanImpulse
                    balloon.velocity = (balloon.velocity + totalDeltaV).clampedMagnitude(MAX_SPEED)

                    // Lever arm from balloon center to contact point on surface
                    val contactOffset = -worldNormal * (balloon.radius * balloon.scale)
                    val spinImpulse = contactOffset.cross(tanImpulse) * SPIN_COUPLING
                    balloon.angularVelocity = (balloon.angularVelocity + spinImpulse)
                        .clampedMagnitude(MAX_ANGULAR_SPEED)

                    val impactSpeed = abs(vn) + vTan.length() * 0.35f
                    if (balloon.hitCooldown <= 0f && impactSpeed > 0.14f) {
                        val isHard = impactSpeed > 1.75f
                        balloon.squashAxisLocal = localNormal
                        balloon.squashVelocity = -(impactSpeed * 2.9f).coerceIn(2.2f, 8.2f)
                        balloon.hitCooldown = 0.11f

                        incrementKeepUp()
                        events.add(
                            GameEvent.BalloonSwatted(
                                balloonId = balloon.id,
                                position = balloon.position,
                                hardHit = isHard,
                                pitchScale = (0.88f + min(0.36f, impactSpeed * 0.12f))
                            )
                        )
                    }
                } else if (hand.speed > 0.15f && hand.velocity.dot(worldNormal) > 0f) {
                    // Gentle push when already moving together
                    val pushSpeed = hand.velocity.dot(worldNormal)
                    balloon.velocity = (balloon.velocity + worldNormal * (pushSpeed * 0.5f))
                        .clampedMagnitude(MAX_SPEED)
                }
                continue
            }

            // --- B. All-Angle 3D Directional Air Wafting & Under-Balloon Updraft ---
            if (hand.speed >= WAFT_MIN_HAND_SPEED) {
                val toBalloon = balloon.position - hand.palmPosition
                val dist = toBalloon.length()
                val velDir = hand.velocity / hand.speed

                // Flat open hand pushes significantly more air than slicing edge-on
                val palmPushFlatness = 0.30f + 0.70f * abs(hand.palmNormal.dot(velDir))

                var appliedAirAccel = Vec3.ZERO
                var ringDir = velDir
                var waftStrength = 0f

                // 1) General 3D directional gust cone (blows balloon up, sideways, diagonally, or down!)
                if (dist in WAFT_MIN_DIST..WAFT_MAX_DIST) {
                    val dirToBalloon = toBalloon / dist
                    val coneAlign = dirToBalloon.dot(velDir)
                    if (coneAlign >= WAFT_CONE_MIN_DOT) {
                        val distFalloff = 1f - ((dist - WAFT_MIN_DIST) / (WAFT_MAX_DIST - WAFT_MIN_DIST))
                        val coneFalloff = (coneAlign - WAFT_CONE_MIN_DOT) / (1f - WAFT_CONE_MIN_DOT)
                        val strength = (hand.speed * palmPushFlatness * distFalloff * (0.45f + 0.55f * coneFalloff))
                            .coerceIn(0f, 2.2f)
                        appliedAirAccel = appliedAirAccel + velDir * (strength * 5.6f)
                        ringDir = velDir
                        waftStrength = max(waftStrength, strength)
                    }
                }

                // 2) Classic under-balloon fanning updraft (even rapid side-to-side waving beneath it lifts!)
                val dy = toBalloon.y
                val horizDist = toBalloon.horizontalLength()
                if (dy in UNDER_WAFT_MIN_GAP..UNDER_WAFT_MAX_GAP && horizDist <= UNDER_WAFT_HORIZ_RADIUS) {
                    val upwardMotion = max(0f, hand.velocity.y)
                    val horizFan = hand.velocity.horizontalLength()
                    val palmUpBonus = max(0.35f, hand.palmNormal.dot(Vec3.UP) * 0.65f + 0.35f)
                    val underPower = (upwardMotion * 1.15f + horizFan * 0.72f) * palmUpBonus
                    if (underPower > 0.32f) {
                        val heightFalloff = 1f - ((dy - UNDER_WAFT_MIN_GAP) / (UNDER_WAFT_MAX_GAP - UNDER_WAFT_MIN_GAP))
                        val radialFalloff = 1f - (horizDist / UNDER_WAFT_HORIZ_RADIUS)
                        val falloff = (heightFalloff * radialFalloff).coerceIn(0.08f, 1f)
                        val liftAccel = (4.8f * underPower * falloff).coerceIn(0f, 8.5f)
                        appliedAirAccel = appliedAirAccel + Vec3(
                            hand.velocity.x * 0.45f * falloff * 3.0f,
                            liftAccel,
                            hand.velocity.z * 0.45f * falloff * 3.0f
                        )
                        if (appliedAirAccel.lengthSq() > 1e-4f) {
                            ringDir = appliedAirAccel.normalized()
                        }
                        waftStrength = max(waftStrength, underPower * falloff)
                    }
                }

                if (waftStrength > 0.20f) {
                    balloon.waitingForFirstTouch = false
                    balloon.velocity = (balloon.velocity + appliedAirAccel * dt).clampedMagnitude(MAX_SPEED)

                    // Gentle aerodynamic swirl torque & elastic air-cushion pulse
                    val gustTorque = toBalloon.normalized().cross(appliedAirAccel) * 0.45f
                    balloon.angularVelocity = (balloon.angularVelocity + gustTorque * dt)
                        .clampedMagnitude(MAX_ANGULAR_SPEED)
                    balloon.squashAxisLocal = invOrient.rotate(ringDir).normalized().let {
                        if (it.lengthSq() > 1e-4f) it else Vec3.UP
                    }
                    balloon.squashVelocity += (1.3f * waftStrength * dt * 10f).coerceAtMost(2.5f)

                    if (balloon.waftCooldown <= 0f) {
                        balloon.waftCooldown = 0.28f
                        val ringStart = hand.palmPosition + ringDir * 0.08f
                        waftEffects.add(
                            WaftEffect(
                                id = nextId++,
                                position = ringStart,
                                velocity = ringDir * (1.05f + min(1.0f, hand.speed * 0.35f)),
                                direction = ringDir,
                                scale = 0.55f
                            )
                        )
                        events.add(
                            GameEvent.BalloonWafted(
                                balloonId = balloon.id,
                                position = balloon.position,
                                waftOrigin = ringStart,
                                strength = waftStrength.coerceIn(0.2f, 1f)
                            )
                        )
                    }
                }
            }
        }
    }

    private fun applySurfaceBounce(
        balloon: Balloon,
        surfaceNormal: Vec3,
        events: MutableList<GameEvent>
    ) {
        val vn = balloon.velocity.dot(surfaceNormal)
        if (vn >= -0.04f) return

        val vTan = balloon.velocity - surfaceNormal * vn
        val normalDelta = surfaceNormal * (-(1f + SURFACE_RESTITUTION) * vn)
        val tanDelta = vTan * (-SURFACE_FRICTION)

        balloon.velocity = (balloon.velocity + normalDelta + tanDelta).clampedMagnitude(MAX_SPEED)

        val contactOffset = -surfaceNormal * (balloon.radius * balloon.scale)
        balloon.angularVelocity = (balloon.angularVelocity + contactOffset.cross(tanDelta) * 16f)
            .clampedMagnitude(MAX_ANGULAR_SPEED)

        val localNormal = balloon.orientation.conjugate().rotate(surfaceNormal).normalized()
        balloon.squashAxisLocal = if (localNormal.lengthSq() > 1e-4f) localNormal else Vec3.UP
        balloon.squashVelocity = -(abs(vn) * 2.4f).coerceIn(1.5f, 5.5f)

        events.add(GameEvent.BalloonBouncedSurface(balloon.id, balloon.position))
    }

    private fun resolveRoomPlaneCollisions(balloon: Balloon, events: MutableList<GameEvent>) {
        val r = balloon.radius * balloon.scale
        val ry = currentVerticalExtent(balloon)
        for (plane in roomPlanes) {
            when (plane.kind) {
                RoomPlaneKind.WALL -> {
                    val rel = balloon.position - plane.center
                    val signedDist = rel.dot(plane.normal)
                    if (signedDist in 0f..r) {
                        val tangent = rel - plane.normal * signedDist
                        if (abs(tangent.x) <= plane.halfWidth + r &&
                            abs(tangent.y) <= plane.halfDepth + r &&
                            abs(tangent.z) <= plane.halfWidth + r
                        ) {
                            balloon.position = balloon.position + plane.normal * (r - signedDist)
                            applySurfaceBounce(balloon, plane.normal, events)
                        }
                    }
                }

                RoomPlaneKind.TABLE -> {
                    // Authentic elastic bounce off real tables (e.g., dribbling a balloon downward onto a table!)
                    val dx = abs(balloon.position.x - plane.center.x)
                    val dz = abs(balloon.position.z - plane.center.z)
                    if (dx <= plane.halfWidth && dz <= plane.halfDepth) {
                        val topY = plane.center.y + ry
                        if (balloon.position.y <= topY && balloon.position.y >= plane.center.y - 0.14f && balloon.velocity.y < 0f) {
                            balloon.position = balloon.position.copy(y = topY)
                            applySurfaceBounce(balloon, Vec3.UP, events)
                        }
                    }
                }

                RoomPlaneKind.FLOOR, RoomPlaneKind.CEILING -> Unit
            }
        }
    }

    private fun resolveBalloonCollisions(events: MutableList<GameEvent>) {
        val active = balloons.filter { it.lifecycle != BalloonLifecycle.DEFLATING }
        for (i in active.indices) {
            for (j in i + 1 until active.size) {
                val a = active[i]
                val b = active[j]
                val delta = b.position - a.position
                val minDist = (a.radius * a.scale) + (b.radius * b.scale)
                val distSq = delta.lengthSq()
                if (distSq in 1e-6f..(minDist * minDist)) {
                    val dist = sqrt(distSq)
                    val n = delta / dist
                    val push = (minDist - dist) * 0.5f
                    a.position = a.position - n * push
                    b.position = b.position + n * push

                    val relVel = b.velocity - a.velocity
                    val vn = relVel.dot(n)
                    if (vn < 0f) {
                        val impulse = n * (-vn * 0.82f)
                        a.velocity = (a.velocity - impulse).clampedMagnitude(MAX_SPEED)
                        b.velocity = (b.velocity + impulse).clampedMagnitude(MAX_SPEED)

                        val vTan = relVel - n * vn
                        val tanImp = vTan * 0.15f
                        a.angularVelocity = (a.angularVelocity + (n * a.radius).cross(tanImp) * 14f)
                            .clampedMagnitude(MAX_ANGULAR_SPEED)
                        b.angularVelocity = (b.angularVelocity + (-n * b.radius).cross(-tanImp) * 14f)
                            .clampedMagnitude(MAX_ANGULAR_SPEED)

                        a.squashAxisLocal = a.orientation.conjugate().rotate(-n).normalized()
                        b.squashAxisLocal = b.orientation.conjugate().rotate(n).normalized()
                        a.squashVelocity = -2.4f
                        b.squashVelocity = -2.4f
                        a.waitingForFirstTouch = false
                        b.waitingForFirstTouch = false
                        events.add(GameEvent.BalloonBouncedSurface(a.id, (a.position + b.position) * 0.5f))
                    }
                }
            }
        }
    }

    private fun triggerFloorDrop(
        balloon: Balloon,
        events: MutableList<GameEvent>,
        toRemove: MutableList<Balloon>
    ) {
        dropCounter++
        val shouldPop = when (dropEffectMode) {
            DropEffectMode.POP -> true
            DropEffectMode.DEFLATE -> false
            DropEffectMode.MIX -> (dropCounter % 2 == 1)
        }

        if (shouldPop) {
            spawnConfettiBurst(balloon.position, balloon.color)
            toRemove.add(balloon)
            events.add(GameEvent.BalloonPopped(balloon.id, balloon.color, balloon.position))
            onDropRecorded("POP! (${balloon.color.label})")
        } else {
            balloon.lifecycle = BalloonLifecycle.DEFLATING
            balloon.deflateElapsed = 0f
            balloon.deflateDuration = 1.35f
            balloon.deflateSpinAxis = Vec3(
                random.nextFloat() - 0.5f,
                0.8f,
                random.nextFloat() - 0.5f
            ).normalized()
            balloon.velocity = Vec3(
                (random.nextFloat() - 0.5f) * 1.4f,
                1.8f,
                (random.nextFloat() - 0.5f) * 1.4f
            )
            events.add(GameEvent.BalloonDeflating(balloon.id, balloon.color, balloon.position))
            onDropRecorded("PFFFRRT! (${balloon.color.label} deflated)")
        }
    }

    private fun stepDeflatingBalloon(
        balloon: Balloon,
        dt: Float,
        toRemove: MutableList<Balloon>
    ) {
        balloon.deflateElapsed += dt
        val u = (balloon.deflateElapsed / balloon.deflateDuration).coerceIn(0f, 1f)
        if (u >= 1f) {
            toRemove.add(balloon)
            return
        }

        val angle = balloon.deflateElapsed * 15.5f + balloon.phaseSeed
        val thrustMag = 6.2f * (1f - u * 0.72f)
        val jetAccel = Vec3(
            cos(angle) * thrustMag,
            sin(angle * 0.73f) * thrustMag * 0.65f + (1f - u) * 2.2f - 1.5f * u,
            sin(angle * 1.17f) * thrustMag
        )

        balloon.velocity = (balloon.velocity + jetAccel * dt).clampedMagnitude(3.6f) * exp(-1.6f * dt)
        balloon.position = balloon.position + balloon.velocity * dt
        if (balloon.position.y < floorY + 0.12f) {
            balloon.position = balloon.position.copy(y = floorY + 0.12f)
            balloon.velocity = balloon.velocity.copy(y = abs(balloon.velocity.y) + 0.6f)
        }

        val jitter = 0.08f * sin(balloon.deflateElapsed * 55f)
        balloon.scale = (1f - 0.85f * u + jitter).coerceIn(0.12f, 1.05f)
        balloon.orientation = (Quat.fromAxisAngle(balloon.deflateSpinAxis, 16f * dt) * balloon.orientation).normalized()
    }

    private fun spawnConfettiBurst(origin: Vec3, color: BalloonColor) {
        val count = 16
        for (i in 0 until count) {
            val azimuth = (2.0 * PI * i / count).toFloat() + (random.nextFloat() - 0.5f) * 0.35f
            val elev = (random.nextFloat() * 0.85f + 0.15f)
            val speed = 1.15f + random.nextFloat() * 1.65f
            val dir = Vec3(
                cos(azimuth) * cos(elev),
                sin(elev),
                sin(azimuth) * cos(elev)
            ).normalized()
            confettiShards.add(
                ConfettiShard(
                    id = nextId++,
                    color = color,
                    position = origin + dir * 0.06f,
                    velocity = dir * speed,
                    rotation = Quat.fromEulerYXZ(
                        random.nextFloat() * 6.28f,
                        random.nextFloat() * 6.28f,
                        random.nextFloat() * 6.28f
                    ),
                    angularAxis = Vec3(
                        random.nextFloat() - 0.5f,
                        random.nextFloat() - 0.5f,
                        random.nextFloat() - 0.5f
                    ).normalized(),
                    angularSpeed = 5f + random.nextFloat() * 9f,
                    maxLifetime = 1.8f + random.nextFloat() * 0.9f
                )
            )
        }
    }

    private fun stepConfettiShards(dt: Float) {
        val expired = mutableListOf<ConfettiShard>()
        for (shard in confettiShards) {
            shard.ageSeconds += dt
            if (shard.ageSeconds >= shard.maxLifetime) {
                expired.add(shard)
                continue
            }
            val drag = shard.velocity * (-3.1f)
            val flutter = Vec3(
                sin(simTime * 7f + shard.id) * 0.45f,
                -1.35f,
                cos(simTime * 6.3f + shard.id) * 0.45f
            )
            shard.velocity = shard.velocity + (drag + flutter) * dt
            shard.position = shard.position + shard.velocity * dt
            if (shard.position.y < floorY + 0.02f) {
                shard.position = shard.position.copy(y = floorY + 0.02f)
                shard.velocity = Vec3(shard.velocity.x * 0.4f, 0f, shard.velocity.z * 0.4f)
            }
            shard.rotation = (Quat.fromAxisAngle(shard.angularAxis, shard.angularSpeed * dt) * shard.rotation).normalized()
        }
        confettiShards.removeAll(expired)
    }

    private fun stepWaftEffects(dt: Float) {
        val expired = mutableListOf<WaftEffect>()
        for (effect in waftEffects) {
            effect.ageSeconds += dt
            if (effect.ageSeconds >= effect.maxLifetime) {
                expired.add(effect)
                continue
            }
            val u = effect.ageSeconds / effect.maxLifetime
            effect.position = effect.position + effect.velocity * dt
            effect.velocity = effect.velocity * exp(-2.0f * dt)
            effect.scale = 0.55f + 1.35f * u
        }
        waftEffects.removeAll(expired)
    }

    private fun updateOffscreenFovCue(dt: Float, events: MutableList<GameEvent>) {
        val invHeadRot = headRotation.conjugate()
        var bestCue: FovCue? = null
        var bestUrgencyScore = Float.NEGATIVE_INFINITY

        for (balloon in balloons) {
            if (balloon.lifecycle == BalloonLifecycle.DEFLATING) continue

            val worldDelta = balloon.position - headPosition
            val dist = worldDelta.length()
            if (dist < 0.05f) continue

            val local = invHeadRot.rotate(worldDelta)
            val forwardDist = -local.z
            val yaw = atan2(local.x, forwardDist)
            val horiz = sqrt(local.x * local.x + forwardDist * forwardDist).coerceAtLeast(1e-4f)
            val pitch = atan2(local.y, horiz)

            val isVisible = forwardDist > 0.1f &&
                abs(yaw) <= VISIBLE_HALF_YAW_RAD &&
                abs(pitch) <= VISIBLE_HALF_PITCH_RAD

            if (isVisible) {
                balloon.offscreenPingTimer = 0f
                continue
            }

            val heightAboveFloor = balloon.position.y - balloon.radius - floorY
            val isUrgent = heightAboveFloor < URGENT_HEIGHT_ABOVE_FLOOR && !balloon.waitingForFirstTouch

            val pingInterval = if (isUrgent) 0.58f else 1.35f
            balloon.offscreenPingTimer += dt
            if (balloon.offscreenPingTimer >= pingInterval) {
                balloon.offscreenPingTimer = 0f
                events.add(
                    GameEvent.BalloonOffscreenPing(
                        balloonId = balloon.id,
                        position = balloon.position,
                        urgent = isUrgent
                    )
                )
            }

            val urgencyScore = (if (isUrgent) 10f else 0f) - heightAboveFloor
            if (urgencyScore > bestUrgencyScore) {
                bestUrgencyScore = urgencyScore

                var dirX = local.x
                var dirY = local.y
                if (forwardDist < 0f && abs(dirX) < 0.08f && abs(dirY) < 0.08f) {
                    dirX = 1f
                }
                val dirMag = sqrt(dirX * dirX + dirY * dirY).coerceAtLeast(1e-4f)
                val nx = dirX / dirMag
                val ny = dirY / dirMag

                val cueLocalX = nx * sin(CUE_EDGE_YAW_RAD) * CUE_DISTANCE_METERS
                val cueLocalY = ny * sin(CUE_EDGE_PITCH_RAD) * CUE_DISTANCE_METERS
                val cueLocalZ = -CUE_DISTANCE_METERS
                val cueWorldPos = headPosition + headRotation.rotate(Vec3(cueLocalX, cueLocalY, cueLocalZ))

                val rollAngle = atan2(ny, nx)
                val cueWorldRot = (headRotation * Quat.fromAxisAngle(Vec3(0f, 0f, 1f), rollAngle)).normalized()

                val pulseSpeed = if (isUrgent) 11f else 4.2f
                val pulseAmp = if (isUrgent) 0.24f else 0.10f
                val pulseScale = 1.0f + sin(simTime * pulseSpeed) * pulseAmp

                bestCue = FovCue(
                    targetBalloonId = balloon.id,
                    worldPosition = cueWorldPos,
                    worldRotation = cueWorldRot,
                    urgent = isUrgent,
                    pulseScale = pulseScale,
                    distanceMeters = dist
                )
            }
        }

        activeFovCue = bestCue
    }

    private fun incrementKeepUp() {
        val nextKeepUps = stats.currentKeepUps + 1
        stats = stats.copy(
            currentKeepUps = nextKeepUps,
            bestKeepUps = max(stats.bestKeepUps, nextKeepUps)
        )
    }

    private fun onDropRecorded(label: String) {
        val remainingFloating = balloons.count { it.lifecycle != BalloonLifecycle.DEFLATING } - 1
        stats = stats.copy(
            totalDrops = stats.totalDrops + 1,
            lastDropLabel = label,
            currentKeepUps = if (remainingFloating <= 0) 0 else stats.currentKeepUps,
            currentStreakSeconds = if (remainingFloating <= 0) 0f else stats.currentStreakSeconds
        )
    }

    private fun refreshStats() {
        stats = stats.copy(
            activeBalloons = balloons.count { it.lifecycle != BalloonLifecycle.DEFLATING }
        )
    }
}
