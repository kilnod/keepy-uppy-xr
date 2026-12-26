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

    @Test
    fun balloonFallsGentlyAtRealisticTerminalVelocity() {
        val engine = BalloonPhysicsEngine(Random(1))
        engine.updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)
        engine.floorY = -10f // high ceiling room so it reaches terminal fall speed

        val (balloon, _) = engine.releaseNewBalloon(
            waitingForFirstTouch = false,
            customPosition = Vec3(0f, 2.0f, -1.2f)
        )
        assertNotNull(balloon)
        balloon!!.velocity = Vec3.ZERO

        repeat(240) { // 4 seconds at 60 Hz
            engine.step(1f / 60f, emptyList())
        }

        val vy = balloon.velocity.y
        assertTrue("Balloon should be descending gently, got vy=$vy", vy < -0.5f && vy > -1.35f)
    }

    @Test
    fun directHandSwatBouncesBalloonUpwardAndIncrementsKeepUps() {
        val engine = BalloonPhysicsEngine(Random(2))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val (balloon, _) = engine.releaseNewBalloon(
            waitingForFirstTouch = false,
            customPosition = Vec3(0f, 1.2f, -1.0f)
        )
        balloon!!.velocity = Vec3(0f, -0.7f, 0f)

        val hand = HandSnapshot(
            side = HandSide.RIGHT,
            palmPosition = Vec3(0f, 1.02f, -1.0f),
            palmNormal = Vec3.UP,
            velocity = Vec3(0.2f, 1.9f, -0.1f),
            speed = 1.91f,
            colliderPoints = listOf(Vec3(0f, 1.02f, -1.0f)),
            isTracked = true
        )

        val events = engine.step(1f / 60f, listOf(hand))

        assertTrue("Balloon should bounce upward after swat", balloon.velocity.y > 1.8f)
        assertEquals(1, engine.stats.currentKeepUps)
        assertTrue(events.any { it is GameEvent.BalloonSwatted })
    }

    @Test
    fun waftingHandUnderBalloonCreatesUpdraftWithoutTouching() {
        val engine = BalloonPhysicsEngine(Random(3))
        engine.updateHeadPose(Vec3(0f, 1.6f, 0f), Quat.IDENTITY)
        val (balloon, _) = engine.releaseNewBalloon(
            waitingForFirstTouch = false,
            customPosition = Vec3(0f, 1.45f, -1.0f)
        )
        balloon!!.velocity = Vec3(0f, -0.55f, 0f)

        // Hand is 0.35m BELOW the balloon (well outside direct collision radius ~0.23m)
        val waftingHand = HandSnapshot(
            side = HandSide.LEFT,
            palmPosition = Vec3(0.05f, 1.10f, -1.0f),
            palmNormal = Vec3.UP,
            velocity = Vec3(0.25f, 1.2f, 0.0f),
            speed = 1.23f,
            colliderPoints = listOf(Vec3(0.05f, 1.10f, -1.0f)),
            isTracked = true
        )

        val initialVy = balloon.velocity.y
        val allEvents = mutableListOf<GameEvent>()
        repeat(20) {
            allEvents += engine.step(1f / 60f, listOf(waftingHand))
        }

        assertTrue(
            "Updraft wafting should lift balloon upward (initialVy=$initialVy, now=${balloon.velocity.y})",
            balloon.velocity.y > initialVy + 0.5f
        )
        assertTrue("Should emit BalloonWafted event", allEvents.any { it is GameEvent.BalloonWafted })
        assertTrue("Should spawn visible rising waft ring", engine.waftEffects.isNotEmpty())
        assertFalse("Should not trigger direct swat when hand is 0.35m below", allEvents.any { it is GameEvent.BalloonSwatted })
    }

    @Test
    fun floorDropTriggersPopConfettiAndDeflateModes() {
        val popEngine = BalloonPhysicsEngine(Random(4)).apply {
            dropEffectMode = DropEffectMode.POP
            updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)
            floorY = 0f
        }
        val (b1, _) = popEngine.releaseNewBalloon(false, Vec3(0f, 0.17f, -1.0f))
        b1!!.velocity = Vec3(0f, -1.0f, 0f)
        val popEvents = popEngine.step(1f / 30f, emptyList())

        assertTrue(popEvents.any { it is GameEvent.BalloonPopped })
        assertTrue("Pop should spawn confetti shards", popEngine.confettiShards.size >= 12)
        assertEquals(0, popEngine.balloons.size)

        val deflateEngine = BalloonPhysicsEngine(Random(5)).apply {
            dropEffectMode = DropEffectMode.DEFLATE
            updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY)
            floorY = 0f
        }
        val (b2, _) = deflateEngine.releaseNewBalloon(false, Vec3(0f, 0.17f, -1.0f))
        b2!!.velocity = Vec3(0f, -1.0f, 0f)
        val defEvents = deflateEngine.step(1f / 30f, emptyList())

        assertTrue(defEvents.any { it is GameEvent.BalloonDeflating })
        assertEquals(BalloonLifecycle.DEFLATING, b2.lifecycle)

        // Advance past deflation duration -> balloon shrinks away and disappears
        repeat(90) {
            deflateEngine.step(1f / 60f, emptyList())
        }
        assertEquals(0, deflateEngine.balloons.size)
    }

    @Test
    fun offscreenCueActivatesWhenBalloonLeaves70DegreeFov() {
        val engine = BalloonPhysicsEngine(Random(6))
        engine.updateHeadPose(Vec3(0f, 1.5f, 0f), Quat.IDENTITY) // looking along -Z
        engine.floorY = 0f

        // Place balloon far to the right (+X) and low near the floor -> outside 70° FOV & urgent!
        val (balloon, _) = engine.releaseNewBalloon(false, Vec3(1.6f, 0.45f, -0.5f))
        assertNotNull(balloon)

        val events = mutableListOf<GameEvent>()
        repeat(45) {
            events += engine.step(1f / 60f, emptyList())
        }

        val cue = engine.activeFovCue
        assertNotNull("Off-screen cue should appear when balloon is outside Aura's 70° FOV", cue)
        assertTrue("Low off-screen balloon should be flagged urgent", cue!!.urgent)
        assertTrue("Cue should be positioned to the right (+X)", cue.worldPosition.x > 0.05f)
        assertTrue("Should emit positional offscreen audio ping", events.any { it is GameEvent.BalloonOffscreenPing })

        // Move balloon directly into center of view -> cue clears
        balloon!!.position = Vec3(0f, 1.5f, -1.3f)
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
