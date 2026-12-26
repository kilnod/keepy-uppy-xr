package com.kilnod.keepyuppyxr.game

enum class BalloonColor(val assetName: String, val label: String) {
    RED("red", "Coral Red"),
    CYAN("cyan", "Electric Cyan"),
    YELLOW("yellow", "Sunny Yellow"),
    MAGENTA("magenta", "Neon Magenta"),
    LIME("lime", "Lime Pop"),
    ORANGE("orange", "Tangerine Glow");

    companion object {
        fun byIndex(index: Int): BalloonColor = entries[Math.floorMod(index, entries.size)]
    }
}

enum class DropEffectMode(val label: String) {
    MIX("Mix (Pop & Deflate)"),
    POP("Pop Burst"),
    DEFLATE("Chaotic Deflate")
}

enum class BalloonLifecycle {
    INFLATING,
    FLOATING,
    DEFLATING
}

enum class HandSide {
    LEFT,
    RIGHT
}

data class HandSnapshot(
    val side: HandSide,
    val palmPosition: Vec3,
    val palmNormal: Vec3,
    val velocity: Vec3,
    val speed: Float,
    val colliderPoints: List<Vec3>,
    val isTracked: Boolean
)

enum class RoomPlaneKind {
    FLOOR,
    CEILING,
    WALL,
    TABLE
}

data class RoomPlane(
    val id: String,
    val kind: RoomPlaneKind,
    val center: Vec3,
    val normal: Vec3,
    val halfWidth: Float,
    val halfDepth: Float
)

data class Balloon(
    val id: Int,
    val color: BalloonColor,
    var position: Vec3,
    var velocity: Vec3 = Vec3.ZERO,
    var radius: Float = 0.165f,
    var verticalRadius: Float = 0.185f,
    var lifecycle: BalloonLifecycle = BalloonLifecycle.INFLATING,
    var ageSeconds: Float = 0f,
    var airborneSeconds: Float = 0f,
    var scale: Float = 0.15f,
    var orientation: Quat = Quat.IDENTITY,
    var angularVelocity: Vec3 = Vec3.ZERO,
    var squashAmount: Float = 0f,
    var squashVelocity: Float = 0f,
    var squashAxisLocal: Vec3 = Vec3.UP,
    var stringTiltX: Float = 0f,
    var stringTiltZ: Float = 0f,
    var hitCooldown: Float = 0f,
    var waftCooldown: Float = 0f,
    var offscreenPingTimer: Float = 0f,
    var phaseSeed: Float = 0f,
    var deflateElapsed: Float = 0f,
    var deflateDuration: Float = 1.35f,
    var deflateSpinAxis: Vec3 = Vec3.UP,
    var waitingForFirstTouch: Boolean = false
)

data class ConfettiShard(
    val id: Int,
    val color: BalloonColor,
    var position: Vec3,
    var velocity: Vec3,
    var rotation: Quat,
    var angularAxis: Vec3,
    var angularSpeed: Float,
    var ageSeconds: Float = 0f,
    val maxLifetime: Float = 2.4f
)

data class WaftEffect(
    val id: Int,
    var position: Vec3,
    var velocity: Vec3,
    var direction: Vec3 = Vec3.UP,
    var ageSeconds: Float = 0f,
    val maxLifetime: Float = 0.65f,
    var scale: Float = 0.65f
)

data class FovCue(
    val targetBalloonId: Int,
    val worldPosition: Vec3,
    val worldRotation: Quat,
    val urgent: Boolean,
    val pulseScale: Float,
    val distanceMeters: Float
)

sealed interface GameEvent {
    data class BalloonSpawned(val balloonId: Int, val position: Vec3) : GameEvent
    data class BalloonSwatted(val balloonId: Int, val position: Vec3, val hardHit: Boolean, val pitchScale: Float) : GameEvent
    data class BalloonWafted(val balloonId: Int, val position: Vec3, val waftOrigin: Vec3, val strength: Float) : GameEvent
    data class BalloonBouncedSurface(val balloonId: Int, val position: Vec3) : GameEvent
    data class BalloonPopped(val balloonId: Int, val color: BalloonColor, val position: Vec3) : GameEvent
    data class BalloonDeflating(val balloonId: Int, val color: BalloonColor, val position: Vec3) : GameEvent
    data class BalloonOffscreenPing(val balloonId: Int, val position: Vec3, val urgent: Boolean) : GameEvent
}

data class GameStats(
    val activeBalloons: Int = 0,
    val currentKeepUps: Int = 0,
    val bestKeepUps: Int = 0,
    val currentStreakSeconds: Float = 0f,
    val bestStreakSeconds: Float = 0f,
    val totalDrops: Int = 0,
    val lastDropLabel: String = ""
)
