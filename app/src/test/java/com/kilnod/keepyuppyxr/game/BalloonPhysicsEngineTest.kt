package com.kilnod.keepyuppyxr.game

import com.kilnod.keepyuppyxr.updater.GitHubReleaseUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class BalloonPhysicsEngineTest {

    private fun spawnFullSizeBalloon(
        engine: BalloonPhysicsEngine,
        position: Vec3,
        velocity: Vec3 = Vec3.ZERO
    ): Balloon {
        val (balloon, _) = engine.releaseNewBalloon(
            waitingForFirstTouch = false,
            customPosition = position
        )
        assertNotNull(balloon)
        balloon!!.scale = 1f
        balloon.lifecycle = BalloonLifecycle.FLOATING
        balloon.velocity = velocity
        return balloon
    }

    @Test
    fun balloonFallsGentlyAtRealisticTerminalVelocity() {
        val engine = BalloonPhysicsEngine(Random(1))
        engine.updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)
        engine.floorY = -10f

        val balloon = spawnFullSizeBalloon(engine, Vec3(0f, 2.0f, -1.2f))

        repeat(240) {
            engine.step(1f / 60f, emptyList())
        }

        val vy = balloon.velocity.y
        assertTrue("Balloon should descend gently near ~0.95 m/s, got vy=$vy", vy < -0.5f && vy > -1.35f)
    }

    @Test
    fun bottomSwatBouncesBalloonUpwardAndIncrementsKeepUps() {
        val engine = BalloonPhysicsEngine(Random(2))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val balloon = spawnFullSizeBalloon(engine, Vec3(0f, 1.2f, -1.0f), Vec3(0f, -0.7f, 0f))

        val hand = HandSnapshot(
            side = HandSide.RIGHT,
            palmPosition = Vec3(0f, 1.00f, -1.0f),
            palmNormal = Vec3.UP,
            velocity = Vec3(0.2f, 1.9f, -0.1f),
            speed = 1.91f,
            colliderPoints = listOf(Vec3(0f, 1.00f, -1.0f)),
            isTracked = true
        )

        val events = engine.step(1f / 60f, listOf(hand))

        assertTrue("Bottom swat should launch balloon upward, got vy=${balloon.velocity.y}", balloon.velocity.y > 1.8f)
        assertEquals(1, engine.stats.currentKeepUps)
        assertTrue(events.any { it is GameEvent.BalloonSwatted })
    }

    @Test
    fun topDownwardSpikeDrivesBalloonDownwardRealistically() {
        val engine = BalloonPhysicsEngine(Random(10))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        engine.floorY = 0f
        val balloon = spawnFullSizeBalloon(engine, Vec3(0f, 1.4f, -1.0f), Vec3(0f, 0.2f, 0f))

        // Hand strikes straight down onto the top crown of the balloon
        val topHand = HandSnapshot(
            side = HandSide.RIGHT,
            palmPosition = Vec3(0f, 1.60f, -1.0f),
            palmNormal = Vec3.DOWN,
            velocity = Vec3(0f, -2.2f, 0f),
            speed = 2.2f,
            colliderPoints = listOf(Vec3(0f, 1.60f, -1.0f)),
            isTracked = true
        )

        val events = engine.step(1f / 60f, listOf(topHand))

        assertTrue(
            "Top downward hit must drive balloon downward, got vy=${balloon.velocity.y}",
            balloon.velocity.y < -2.0f
        )
        assertTrue("Top hit should squash along vertical Y axis", abs(balloon.squashAxisLocal.y) > 0.85f)
        assertTrue(events.any { it is GameEvent.BalloonSwatted })
    }

    @Test
    fun sideHorizontalSlapPushesBalloonSidewaysAndCompressesAlongX() {
        val engine = BalloonPhysicsEngine(Random(11))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val balloon = spawnFullSizeBalloon(engine, Vec3(0f, 1.3f, -1.0f), Vec3.ZERO)

        // Hand slaps from the left (-X) moving fast toward +X
        val sideHand = HandSnapshot(
            side = HandSide.LEFT,
            palmPosition = Vec3(-0.19f, 1.3f, -1.0f),
            palmNormal = Vec3.RIGHT,
            velocity = Vec3(2.4f, 0f, 0f),
            speed = 2.4f,
            colliderPoints = listOf(Vec3(-0.19f, 1.3f, -1.0f)),
            isTracked = true
        )

        val events = engine.step(1f / 60f, listOf(sideHand))

        assertTrue(
            "Side slap should send balloon strongly toward +X, got vx=${balloon.velocity.x}",
            balloon.velocity.x > 2.2f
        )
        assertTrue(
            "Side slap should not artificially pop upward, got vy=${balloon.velocity.y}",
            abs(balloon.velocity.y) < 0.4f
        )
        assertTrue("Side slap should squash along X axis", abs(balloon.squashAxisLocal.x) > 0.85f)
        assertTrue(events.any { it is GameEvent.BalloonSwatted })
    }

    @Test
    fun risingBalloonBouncesDownOffStationaryHandAbove() {
        val engine = BalloonPhysicsEngine(Random(12))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val balloon = spawnFullSizeBalloon(engine, Vec3(0f, 1.35f, -1.0f), Vec3(0f, 1.6f, 0f))

        // Stationary hand hovering directly over the rising balloon
        val staticHand = HandSnapshot(
            side = HandSide.RIGHT,
            palmPosition = Vec3(0f, 1.56f, -1.0f),
            palmNormal = Vec3.DOWN,
            velocity = Vec3.ZERO,
            speed = 0f,
            colliderPoints = listOf(Vec3(0f, 1.56f, -1.0f)),
            isTracked = true
        )

        engine.step(1f / 60f, listOf(staticHand))

        assertTrue(
            "Rising balloon hitting stationary hand from below should rebound downward, got vy=${balloon.velocity.y}",
            balloon.velocity.y < -0.8f
        )
    }

    @Test
    fun glancingBrushCreates3DSpinAndBuoyancySelfRightsBalloon() {
        val engine = BalloonPhysicsEngine(Random(13))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        engine.floorY = -5f
        val balloon = spawnFullSizeBalloon(engine, Vec3(0f, 1.4f, -1.0f), Vec3.ZERO)

        // Glancing brush across the top moving toward +X and slightly downward
        val brushHand = HandSnapshot(
            side = HandSide.RIGHT,
            palmPosition = Vec3(0f, 1.60f, -1.0f),
            palmNormal = Vec3.DOWN,
            velocity = Vec3(2.5f, -0.5f, 0f),
            speed = 2.55f,
            colliderPoints = listOf(Vec3(0f, 1.60f, -1.0f)),
            isTracked = true
        )

        engine.step(1f / 60f, listOf(brushHand))

        assertTrue(
            "Glancing top brush toward +X should create negative Z spin, got omega=${balloon.angularVelocity}",
            balloon.angularVelocity.z < -0.5f
        )

        // Manually tilt balloon 60 degrees and verify knot-down buoyancy torque rights it upright
        balloon.orientation = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 1.05f)
        balloon.angularVelocity = Vec3.ZERO
        val initialUpY = balloon.orientation.rotate(Vec3.UP).y

        repeat(150) {
            engine.step(1f / 60f, emptyList())
        }
        val finalUpY = balloon.orientation.rotate(Vec3.UP).y
        assertTrue("Buoyancy-offset torque should self-right balloon upright ($initialUpY -> $finalUpY)", finalUpY > 0.92f)
    }

    @Test
    fun waftingHandUnderAndBesideBalloonCreatesDirectionalAirflow() {
        // 1. Classic upward waft underneath
        val engineUp = BalloonPhysicsEngine(Random(3))
        engineUp.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val bUp = spawnFullSizeBalloon(engineUp, Vec3(0f, 1.45f, -1.0f), Vec3(0f, -0.55f, 0f))

        val waftUpHand = HandSnapshot(
            side = HandSide.LEFT,
            palmPosition = Vec3(0.05f, 1.10f, -1.0f),
            palmNormal = Vec3.UP,
            velocity = Vec3(0.25f, 1.2f, 0.0f),
            speed = 1.23f,
            colliderPoints = listOf(Vec3(0.05f, 1.10f, -1.0f)),
            isTracked = true
        )

        val initialVy = bUp.velocity.y
        val upEvents = mutableListOf<GameEvent>()
        repeat(20) { upEvents += engineUp.step(1f / 60f, listOf(waftUpHand)) }

        assertTrue("Updraft waft should lift balloon upward", bUp.velocity.y > initialVy + 0.5f)
        assertTrue(upEvents.any { it is GameEvent.BalloonWafted })
        assertTrue(engineUp.waftEffects.isNotEmpty())
        assertFalse(upEvents.any { it is GameEvent.BalloonSwatted })

        // 2. Sideways air waft blowing balloon horizontally from the left without touching!
        val engineSide = BalloonPhysicsEngine(Random(14))
        engineSide.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val bSide = spawnFullSizeBalloon(engineSide, Vec3(0.0f, 1.4f, -1.0f), Vec3.ZERO)

        val waftSideHand = HandSnapshot(
            side = HandSide.LEFT,
            palmPosition = Vec3(-0.42f, 1.4f, -1.0f),
            palmNormal = Vec3.RIGHT,
            velocity = Vec3(1.6f, 0f, 0f),
            speed = 1.6f,
            colliderPoints = listOf(Vec3(-0.42f, 1.4f, -1.0f)),
            isTracked = true
        )

        val sideEvents = mutableListOf<GameEvent>()
        repeat(15) { sideEvents += engineSide.step(1f / 60f, listOf(waftSideHand)) }

        assertTrue("Sideways waft should blow balloon toward +X, got vx=${bSide.velocity.x}", bSide.velocity.x > 0.35f)
        assertTrue(sideEvents.any { it is GameEvent.BalloonWafted })
        assertTrue("Sideways waft ring should orient toward +X", engineSide.waftEffects.first().direction.x > 0.7f)
    }

    @Test
    fun pointerTapAtTopCrownPushesBalloonDownward() {
        val engine = BalloonPhysicsEngine(Random(15))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val balloon = spawnFullSizeBalloon(engine, Vec3(0f, 1.4f, -1.0f), Vec3.ZERO)

        val events = engine.tapBalloon(
            balloonId = balloon.id,
            hitPosition = Vec3(0f, 1.58f, -1.0f),
            rayDirection = Vec3(0f, -1f, 0f)
        )

        assertTrue("Tapping top crown should push balloon downward, got vy=${balloon.velocity.y}", balloon.velocity.y < -1.5f)
        assertTrue(events.any { it is GameEvent.BalloonSwatted })
    }

    @Test
    fun floorDropTriggersPopConfettiAndDeflateModes() {
        val popEngine = BalloonPhysicsEngine(Random(4)).apply {
            dropEffectMode = DropEffectMode.POP
            updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)
            floorY = 0f
        }
        spawnFullSizeBalloon(popEngine, Vec3(0f, 0.19f, -1.0f), Vec3(0f, -1.0f, 0f))
        val popEvents = popEngine.step(1f / 30f, emptyList())

        assertTrue(popEvents.any { it is GameEvent.BalloonPopped })
        assertTrue("Pop should spawn confetti shards", popEngine.confettiShards.size >= 12)
        assertEquals(0, popEngine.balloons.size)

        val deflateEngine = BalloonPhysicsEngine(Random(5)).apply {
            dropEffectMode = DropEffectMode.DEFLATE
            updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)
            floorY = 0f
        }
        val b2 = spawnFullSizeBalloon(deflateEngine, Vec3(0f, 0.19f, -1.0f), Vec3(0f, -1.0f, 0f))
        val defEvents = deflateEngine.step(1f / 30f, emptyList())

        assertTrue(defEvents.any { it is GameEvent.BalloonDeflating })
        assertEquals(BalloonLifecycle.DEFLATING, b2.lifecycle)

        repeat(90) {
            deflateEngine.step(1f / 60f, emptyList())
        }
        assertEquals(0, deflateEngine.balloons.size)
    }

    @Test
    fun offscreenCueActivatesWhenBalloonLeaves70DegreeFov() {
        val engine = BalloonPhysicsEngine(Random(6))
        engine.updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)
        engine.floorY = 0f

        val balloon = spawnFullSizeBalloon(engine, Vec3(1.6f, 0.45f, -0.5f))

        val events = mutableListOf<GameEvent>()
        repeat(45) {
            events += engine.step(1f / 60f, emptyList())
        }

        val cue = engine.activeFovCue
        assertNotNull("Off-screen cue should appear when balloon is outside Aura's 70° FOV", cue)
        assertTrue("Low off-screen balloon should be flagged urgent", cue!!.urgent)
        assertTrue("Cue should be positioned to the right (+X)", cue.worldPosition.x > 0.05f)
        assertTrue("Should emit positional offscreen audio ping", events.any { it is GameEvent.BalloonOffscreenPing })

        balloon.position = Vec3(0f, 1.5f, -1.3f)
        balloon.velocity = Vec3.ZERO
        engine.step(1f / 60f, emptyList())
        assertNull("On-screen balloon should not show off-screen cue", engine.activeFovCue)
    }

    @Test
    fun canReleaseMultipleBalloonsUpToMaxCap() {
        val engine = BalloonPhysicsEngine(Random(7))
        engine.updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)

        repeat(BalloonPhysicsEngine.MAX_ACTIVE_BALLOONS) {
            val (b, _) = engine.releaseNewBalloon()
            assertNotNull(b)
        }
        val (overflow, _) = engine.releaseNewBalloon()
        assertNull(overflow)
        assertEquals(BalloonPhysicsEngine.MAX_ACTIVE_BALLOONS, engine.stats.activeBalloons)
    }

    @Test
    fun semverTagMapsToMonotonicVersionCode() {
        assertEquals(10000, GitHubReleaseUpdater.parseVersionCodeFromTag("v1.0.0"))
        assertEquals(10001, GitHubReleaseUpdater.parseVersionCodeFromTag("v1.0.1"))
        assertEquals(10203, GitHubReleaseUpdater.parseVersionCodeFromTag("1.2.3"))
        assertEquals(20000, GitHubReleaseUpdater.parseVersionCodeFromTag("v2.0.0-beta1"))
        assertNull(GitHubReleaseUpdater.parseVersionCodeFromTag("invalid"))
        assertTrue(
            GitHubReleaseUpdater.parseVersionCodeFromTag("v1.0.1")!! >
                GitHubReleaseUpdater.parseVersionCodeFromTag("v1.0.0")!!
        )
    }

    @Test
    fun detectedFloorPlaneOverridesFallbackFloorY() {
        val engine = BalloonPhysicsEngine(Random(8))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        engine.updateRoomPlanes(
            listOf(
                RoomPlane(
                    id = "floor-1",
                    kind = RoomPlaneKind.FLOOR,
                    center = Vec3(0f, 0.05f, -1f),
                    normal = Vec3.UP,
                    halfWidth = 3f,
                    halfDepth = 3f
                )
            )
        )
        assertTrue(engine.hasDetectedFloor)
        assertTrue(abs(engine.floorY - 0.05f) < 1e-4f)
    }
}
