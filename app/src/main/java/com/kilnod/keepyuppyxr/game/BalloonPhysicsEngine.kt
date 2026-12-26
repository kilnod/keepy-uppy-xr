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
 * Physics highlights:
 * - Soft effective gravity + quadratic aerodynamic drag -> realistic ~0.95 m/s floaty fall.
 * - Gentle vortex-shedding horizontal flutter & ambient room drafts.
 * - Self-righting pendulum tilt + elastic squash-and-stretch + trailing string sway.
 * - Direct bare-hand swatting across all hand joint colliders + gaze/puck tap impulses.
 * - Hand wafting / updraft fanning: moving or scooping your palm underneath a balloon
 *   lifts it smoothly on a cushion of air with visible air-puff rings and airy audio.
 * - Real-world room floor, ceiling, table, and wall interaction with soft room bounds.
 * - Joyful drop consequences: explosive confetti POP or chaotic corkscrew DEFLATE!
 * - Off-screen 70-degree FOV directional cue arrow + positional audio locator pings.
 */
class BalloonPhysicsEngine(
    private val random: Random = Random.Default
) {
    companion object {
        const val MAX_ACTIVE_BALLOONS = 6
        const val DEFAULT_BALLOON_RADIUS = 0.165f

        // Realistic party-balloon aerodynamics
        const val EFFECTIVE_GRAVITY = 1.08f         // m/s^2 (gentle buoyancy-countered fall)
        const val QUADRATIC_DRAG = 1.15f            // strong quadratic air drag -> ~0.97 m/s terminal velocity
        const val LINEAR_DRAG = 0.42f               // viscous air damping
        const val MAX_SPEED = 4.8f                  // terminal cap on hard swats

        // Room & safety bounds (gentle soft tether so balloons stay playable in 70-deg FOV)
        const val DEFAULT_FLOOR_OFFSET = 1.48f      // fallback floor distance below initial head height
        const val SOFT_ROOM_RADIUS = 2.45f          // gentle inward drift beyond this radius from play center
        const val SOFT_CEILING_HEIGHT = 2.65f       // default max ceiling above floor if no ceiling plane

        // Hand collision & wafting parameters
        const val HAND_COLLIDER_RADIUS = 0.068f
        const val WAFT_MIN_VERTICAL_GAP = 0.07f
        const val WAFT_MAX_VERTICAL_GAP = 0.82f
        const val WAFT_HORIZONTAL_RADIUS = 0.50f
        const val WAFT_MIN_HAND_SPEED = 0.34f

        // XREAL AURA 70° diagonal FOV comfort window (~56° H x ~36° V)
        const val VISIBLE_HALF_YAW_RAD = 0.45f      // ~25.8 deg
        const val VISIBLE_HALF_PITCH_RAD = 0.28f    // ~16.0 deg
        const val CUE_DISTANCE_METERS = 0.88f
        const val CUE_EDGE_YAW_RAD = 0.36f          // sits cleanly inside the 70° optical display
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

    /**
     * Releases a brand new glossy balloon gracefully in front of the player's gaze.
     * Returns null if already at [MAX_ACTIVE_BALLOONS].
     */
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
     * Direct interactive tap/pinch/puck impulse on a specific balloon (accessible fallback
     * alongside bare-hand swatting).
     */
    fun tapBalloon(balloonId: Int, boostUp: Float = 2.35f): List<GameEvent> {
        val balloon = balloons.firstOrNull {
            it.id == balloonId && it.lifecycle != BalloonLifecycle.DEFLATING
        } ?: return emptyList()

        balloon.waitingForFirstTouch = false
        val awayFromHead = (balloon.position - headPosition).let {
            Vec3(it.x, 0f, it.z).normalized()
        }
        // Slight playful horizontal nudge toward center of room so taps stay reachable
        val towardCenter = Vec3(playCenterXZ.x - balloon.position.x, 0f, playCenterXZ.z - balloon.position.z)
        val horiz = (awayFromHead * 0.25f + towardCenter * 0.30f).clampedMagnitude(0.95f)
        balloon.velocity = Vec3(
            balloon.velocity.x * 0.35f + horiz.x,
            max(balloon.velocity.y * 0.25f, 0f) + boostUp,
            balloon.velocity.z * 0.35f + horiz.z
        ).clampedMagnitude(MAX_SPEED)
        balloon.squashVelocity = -5.2f
        balloon.yawSpeed += (random.nextFloat() - 0.5f) * 3.5f
        balloon.hitCooldown = 0.14f

        incrementKeepUp()
        return listOf(
            GameEvent.BalloonSwatted(
                balloonId = balloon.id,
                position = balloon.position,
                hardHit = false,
                pitchScale = 0.96f + random.nextFloat() * 0.14f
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

        // Update balloons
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

        // Update balloon-to-balloon soft elastic bounces when multiple balloons are in play!
        resolveBalloonCollisions(events)

        // Update confetti shards
        stepConfettiShards(dt)

        // Update waft visual rings
        stepWaftEffects(dt)

        // Streak timer advances whenever at least one live floating balloon is active (not waiting)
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

        // Update off-screen 70-degree FOV directional cue + spatial locator pings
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
            // Gentle inviting bob right in front of the player until first swat/waft/tap
            val bobVelY = cos(simTime * 2.1f + balloon.phaseSeed) * 0.08f
            balloon.position = balloon.position + Vec3(0f, bobVelY * dt, 0f)
            balloon.yaw += dt * 0.28f
            balloon.tiltX = sin(simTime * 1.4f + balloon.phaseSeed) * 0.05f
            balloon.tiltZ = cos(simTime * 1.1f + balloon.phaseSeed) * 0.05f
            balloon.stringTiltX = balloon.tiltX * 1.4f
            balloon.stringTiltZ = balloon.tiltZ * 1.4f
            checkHandInteractions(balloon, dt, hands, events)
            return
        }

        balloon.airborneSeconds += dt

        // 1. Aerodynamic forces: gentle effective gravity + quadratic air drag + ambient flutter
        val speed = balloon.velocity.length()
        val dragAccel = if (speed > 1e-4f) {
            balloon.velocity * (-(QUADRATIC_DRAG * speed + LINEAR_DRAG))
        } else {
            Vec3.ZERO
        }

        // Vortex-shedding lateral flutter proportional to vertical fall + soft room air currents
        val fallFactor = max(0f, -balloon.velocity.y)
        val flutterX = sin(simTime * 2.6f + balloon.phaseSeed) * (0.14f + 0.35f * fallFactor) +
            cos(simTime * 1.13f + balloon.phaseSeed * 1.7f) * 0.09f
        val flutterZ = cos(simTime * 2.3f + balloon.phaseSeed * 0.8f) * (0.14f + 0.35f * fallFactor) +
            sin(simTime * 0.97f + balloon.phaseSeed * 2.1f) * 0.09f

        // Gentle inward tether if balloon wanders past soft room radius
        val offsetXZ = Vec3(balloon.position.x - playCenterXZ.x, 0f, balloon.position.z - playCenterXZ.z)
        val distXZ = offsetXZ.length()
        val tetherAccel = if (distXZ > SOFT_ROOM_RADIUS) {
            val excess = distXZ - SOFT_ROOM_RADIUS
            offsetXZ.normalized() * (-excess * 2.2f)
        } else {
            Vec3.ZERO
        }

        val totalAccel = Vec3(
            dragAccel.x + flutterX + tetherAccel.x,
            -EFFECTIVE_GRAVITY + dragAccel.y,
            dragAccel.z + flutterZ + tetherAccel.z
        )

        balloon.velocity = (balloon.velocity + totalAccel * dt).clampedMagnitude(MAX_SPEED)
        balloon.position = balloon.position + balloon.velocity * dt

        // 2. Hand interactions (direct swatting + upward palm wafting!)
        checkHandInteractions(balloon, dt, hands, events)

        // 3. Ceiling bounce
        val maxY = ceilingY - balloon.radius
        if (balloon.position.y > maxY) {
            balloon.position = balloon.position.copy(y = maxY)
            if (balloon.velocity.y > 0.05f) {
                balloon.velocity = balloon.velocity.copy(y = -balloon.velocity.y * 0.42f)
                balloon.squashVelocity = -2.4f
                events.add(GameEvent.BalloonBouncedSurface(balloon.id, balloon.position))
            }
        }

        // 4. Detected real-world table & wall bounces
        resolveRoomPlaneCollisions(balloon, events)

        // 5. Floor drop check!
        val minY = floorY + balloon.radius
        if (balloon.position.y <= minY) {
            balloon.position = balloon.position.copy(y = minY)
            triggerFloorDrop(balloon, events, toRemove)
            return
        }

        // 6. Visual secondary motion: self-righting pendulum tilt, squash-stretch spring, string lag
        val targetTiltZ = (-balloon.velocity.x * 0.22f).coerceIn(-0.42f, 0.42f)
        val targetTiltX = (balloon.velocity.z * 0.22f).coerceIn(-0.42f, 0.42f)
        val tiltBlend = 1f - exp(-6.5f * dt)
        balloon.tiltX += (targetTiltX - balloon.tiltX) * tiltBlend
        balloon.tiltZ += (targetTiltZ - balloon.tiltZ) * tiltBlend

        // Damped harmonic spring for squash-and-stretch
        val springForce = -78f * balloon.squashAmount - 10.5f * balloon.squashVelocity
        balloon.squashVelocity += springForce * dt
        balloon.squashAmount = (balloon.squashAmount + balloon.squashVelocity * dt).coerceIn(-0.32f, 0.28f)

        balloon.yaw += balloon.yawSpeed * dt
        balloon.yawSpeed *= exp(-1.8f * dt)

        // String lags behind balloon horizontal motion like a soft ribbon
        val targetStringZ = (-balloon.velocity.x * 0.45f).coerceIn(-0.78f, 0.78f)
        val targetStringX = (balloon.velocity.z * 0.45f).coerceIn(-0.78f, 0.78f)
        val stringBlend = 1f - exp(-4.0f * dt)
        balloon.stringTiltX += (targetStringX - balloon.stringTiltX) * stringBlend
        balloon.stringTiltZ += (targetStringZ - balloon.stringTiltZ) * stringBlend
    }

    private fun checkHandInteractions(
        balloon: Balloon,
        dt: Float,
        hands: List<HandSnapshot>,
        events: MutableList<GameEvent>
    ) {
        val hitDist = balloon.radius + HAND_COLLIDER_RADIUS
        val hitDistSq = hitDist * hitDist

        for (hand in hands) {
            if (!hand.isTracked) continue

            // --- A. Direct Hand Swat / Bap ---
            if (balloon.hitCooldown <= 0f) {
                var closestPoint: Vec3? = null
                var closestSq = hitDistSq
                for (pt in hand.colliderPoints) {
                    val dSq = (balloon.position - pt).lengthSq()
                    if (dSq < closestSq) {
                        closestSq = dSq
                        closestPoint = pt
                    }
                }

                if (closestPoint != null) {
                    balloon.waitingForFirstTouch = false
                    val normal = (balloon.position - closestPoint).let {
                        if (it.lengthSq() > 1e-5f) it.normalized() else Vec3.UP
                    }

                    // Push balloon out of overlap cleanly
                    val dist = sqrt(closestSq)
                    val overlap = hitDist - dist
                    if (overlap > 0f) {
                        balloon.position = balloon.position + normal * (overlap + 0.01f)
                    }

                    // Combine hand momentum + natural upward keepy-uppy bounce
                    val approachSpeed = max(0f, hand.velocity.dot(normal))
                    val rawHandSpeed = hand.speed
                    val isHard = rawHandSpeed > 1.65f || approachSpeed > 1.4f

                    val upwardBoost = (1.85f + max(0f, hand.velocity.y) * 0.92f + rawHandSpeed * 0.42f)
                        .coerceIn(1.85f, 4.35f)
                    val lateralFromHand = Vec3(
                        hand.velocity.x * 0.78f + normal.x * (0.65f + approachSpeed * 0.35f),
                        0f,
                        hand.velocity.z * 0.78f + normal.z * (0.65f + approachSpeed * 0.35f)
                    ).clampedMagnitude(2.45f)

                    balloon.velocity = Vec3(
                        lateralFromHand.x,
                        upwardBoost,
                        lateralFromHand.z
                    ).clampedMagnitude(MAX_SPEED)

                    balloon.squashVelocity = if (isHard) -7.8f else -4.6f
                    balloon.yawSpeed += (normal.x * hand.velocity.z - normal.z * hand.velocity.x) * 4.5f
                    balloon.hitCooldown = 0.14f

                    incrementKeepUp()
                    events.add(
                        GameEvent.BalloonSwatted(
                            balloonId = balloon.id,
                            position = balloon.position,
                            hardHit = isHard,
                            pitchScale = (0.90f + min(0.32f, rawHandSpeed * 0.12f))
                        )
                    )
                    continue
                }
            }

            // --- B. Hand Wafting / Updraft Fanning Under the Balloon ---
            val toBalloon = balloon.position - hand.palmPosition
            val dy = toBalloon.y
            val horizDist = toBalloon.horizontalLength()

            if (dy in WAFT_MIN_VERTICAL_GAP..WAFT_MAX_VERTICAL_GAP &&
                horizDist <= WAFT_HORIZONTAL_RADIUS &&
                hand.speed >= WAFT_MIN_HAND_SPEED
            ) {
                // Updraft works both when scooping upward (vy > 0) AND fanning horizontally beneath it!
                val upwardMotion = max(0f, hand.velocity.y)
                val horizontalFan = hand.velocity.horizontalLength()
                // Palm alignment bonus when palm faces generally upward toward the balloon
                val palmUpAlignment = max(0.35f, hand.palmNormal.dot(Vec3.UP) * 0.65f + 0.35f)
                val airPower = (upwardMotion * 1.35f + horizontalFan * 0.68f) * palmUpAlignment

                if (airPower > 0.32f) {
                    balloon.waitingForFirstTouch = false
                    val heightFalloff = 1f - ((dy - WAFT_MIN_VERTICAL_GAP) / (WAFT_MAX_VERTICAL_GAP - WAFT_MIN_VERTICAL_GAP))
                    val radialFalloff = 1f - (horizDist / WAFT_HORIZONTAL_RADIUS)
                    val falloff = (heightFalloff * radialFalloff).coerceIn(0.08f, 1f)

                    // Smooth aerodynamic cushion lifting the balloon upward + gently steering with airflow
                    val liftAccelY = (5.4f * airPower * falloff).coerceIn(0f, 9.5f)
                    val driftX = hand.velocity.x * 0.55f * falloff
                    val driftZ = hand.velocity.z * 0.55f * falloff

                    balloon.velocity = Vec3(
                        balloon.velocity.x + driftX * dt * 4.2f,
                        min(balloon.velocity.y + liftAccelY * dt, 2.55f),
                        balloon.velocity.z + driftZ * dt * 4.2f
                    ).clampedMagnitude(MAX_SPEED)

                    // Subtle joyful swell / flutter in the updraft
                    balloon.squashVelocity += 1.4f * falloff * dt * 12f
                    balloon.yawSpeed += (hand.velocity.x - hand.velocity.z) * 0.8f * dt

                    if (balloon.waftCooldown <= 0f) {
                        balloon.waftCooldown = 0.28f
                        val ringStart = hand.palmPosition + Vec3(0f, 0.08f, 0f)
                        waftEffects.add(
                            WaftEffect(
                                id = nextId++,
                                position = ringStart,
                                velocity = Vec3(hand.velocity.x * 0.25f, 1.05f + upwardMotion * 0.35f, hand.velocity.z * 0.25f),
                                scale = 0.55f
                            )
                        )
                        events.add(
                            GameEvent.BalloonWafted(
                                balloonId = balloon.id,
                                position = balloon.position,
                                waftOrigin = ringStart,
                                strength = (airPower * falloff).coerceIn(0.2f, 1f)
                            )
                        )
                    }
                }
            }
        }
    }

    private fun resolveRoomPlaneCollisions(balloon: Balloon, events: MutableList<GameEvent>) {
        for (plane in roomPlanes) {
            when (plane.kind) {
                RoomPlaneKind.WALL -> {
                    val rel = balloon.position - plane.center
                    val signedDist = rel.dot(plane.normal)
                    if (signedDist in 0f..balloon.radius) {
                        val tangent = rel - plane.normal * signedDist
                        if (abs(tangent.x) <= plane.halfWidth + balloon.radius &&
                            abs(tangent.y) <= plane.halfDepth + balloon.radius &&
                            abs(tangent.z) <= plane.halfWidth + balloon.radius
                        ) {
                            balloon.position = balloon.position + plane.normal * (balloon.radius - signedDist)
                            val vn = balloon.velocity.dot(plane.normal)
                            if (vn < -0.08f) {
                                balloon.velocity = balloon.velocity - plane.normal * (vn * 1.55f)
                                balloon.squashVelocity = -2.2f
                                events.add(GameEvent.BalloonBouncedSurface(balloon.id, balloon.position))
                            }
                        }
                    }
                }

                RoomPlaneKind.TABLE -> {
                    // Playful soft bounce off real tables so furniture feels solid without unfairly dropping!
                    val dx = abs(balloon.position.x - plane.center.x)
                    val dz = abs(balloon.position.z - plane.center.z)
                    if (dx <= plane.halfWidth && dz <= plane.halfDepth) {
                        val topY = plane.center.y + balloon.radius
                        if (balloon.position.y <= topY && balloon.position.y >= plane.center.y - 0.12f && balloon.velocity.y < 0f) {
                            balloon.position = balloon.position.copy(y = topY)
                            balloon.velocity = balloon.velocity.copy(y = max(0.55f, -balloon.velocity.y * 0.62f))
                            balloon.squashVelocity = -2.8f
                            events.add(GameEvent.BalloonBouncedSurface(balloon.id, balloon.position))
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
                val minDist = a.radius + b.radius
                val distSq = delta.lengthSq()
                if (distSq in 1e-6f..(minDist * minDist)) {
                    val dist = sqrt(distSq)
                    val n = delta / dist
                    val push = (minDist - dist) * 0.5f
                    a.position = a.position - n * push
                    b.position = b.position + n * push

                    val relVel = (b.velocity - a.velocity).dot(n)
                    if (relVel < 0f) {
                        val impulse = n * (-relVel * 0.72f)
                        a.velocity = a.velocity - impulse
                        b.velocity = b.velocity + impulse
                        a.squashVelocity = -2.2f
                        b.squashVelocity = -2.2f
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

        // Wild corkscrew jet-thrust trajectory like an untied balloon zipping around the room!
        val angle = balloon.deflateElapsed * 15.5f + balloon.phaseSeed
        val thrustMag = 6.2f * (1f - u * 0.72f)
        val jetAccel = Vec3(
            cos(angle) * thrustMag,
            sin(angle * 0.73f) * thrustMag * 0.65f + (1f - u) * 2.2f - 1.5f * u,
            sin(angle * 1.17f) * thrustMag
        )

        balloon.velocity = (balloon.velocity + jetAccel * dt).clampedMagnitude(3.6f) * exp(-1.6f * dt)
        balloon.position = balloon.position + balloon.velocity * dt
        // Keep deflating balloon above floor so it zips visibly through the room
        if (balloon.position.y < floorY + 0.12f) {
            balloon.position = balloon.position.copy(y = floorY + 0.12f)
            balloon.velocity = balloon.velocity.copy(y = abs(balloon.velocity.y) + 0.6f)
        }

        // Rapidly sputter-shrink with comedic jitter
        val jitter = 0.08f * sin(balloon.deflateElapsed * 55f)
        balloon.scale = (1f - 0.85f * u + jitter).coerceIn(0.12f, 1.05f)
        balloon.yaw += dt * 16f
        balloon.tiltX = sin(angle) * 0.95f
        balloon.tiltZ = cos(angle) * 0.95f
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
            // High flutter drag so latex scraps drift lazily downward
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

    /**
     * Evaluates all active balloons against XREAL AURA's ~70° optical FOV.
     * Computes a head-relative directional 3D chevron cue for the most urgent off-screen
     * balloon AND triggers periodic positional locator audio pings from off-screen balloons.
     */
    private fun updateOffscreenFovCue(dt: Float, events: MutableList<GameEvent>) {
        val invHeadRot = headRotation.conjugate()
        var bestCue: FovCue? = null
        var bestUrgencyScore = Float.NEGATIVE_INFINITY

        for (balloon in balloons) {
            if (balloon.lifecycle == BalloonLifecycle.DEFLATING) continue

            val worldDelta = balloon.position - headPosition
            val dist = worldDelta.length()
            if (dist < 0.05f) continue

            // Transform into head-local space: -Z is forward, +X is right, +Y is up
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

            // Periodic spatial audio locator ping from off-screen balloon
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

            // Pick the most urgent off-screen balloon for the HUD directional chevron
            val urgencyScore = (if (isUrgent) 10f else 0f) - heightAboveFloor
            if (urgencyScore > bestUrgencyScore) {
                bestUrgencyScore = urgencyScore

                // Screen-plane direction vector pointing toward the off-screen balloon
                var dirX = local.x
                var dirY = local.y
                if (forwardDist < 0f && abs(dirX) < 0.08f && abs(dirY) < 0.08f) {
                    // Directly behind user: nudge right so chevron guides a clean turn
                    dirX = 1f
                }
                val dirMag = sqrt(dirX * dirX + dirY * dirY).coerceAtLeast(1e-4f)
                val nx = dirX / dirMag
                val ny = dirY / dirMag

                // Place arrow cleanly on an elliptical inner-FOV edge comfortable for XREAL AURA
                val cueLocalX = nx * sin(CUE_EDGE_YAW_RAD) * CUE_DISTANCE_METERS
                val cueLocalY = ny * sin(CUE_EDGE_PITCH_RAD) * CUE_DISTANCE_METERS
                val cueLocalZ = -CUE_DISTANCE_METERS
                val cueWorldPos = headPosition + headRotation.rotate(Vec3(cueLocalX, cueLocalY, cueLocalZ))

                // Chevron mesh points +X in its local XY plane -> rotate around local Z by atan2(ny, nx)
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
