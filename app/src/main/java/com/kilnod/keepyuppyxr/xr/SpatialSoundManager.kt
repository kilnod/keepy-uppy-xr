package com.kilnod.keepyuppyxr.xr

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.PointSourceParams
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.SpatialSoundPool
import androidx.xr.scenecore.scene
import com.kilnod.keepyuppyxr.game.Vec3

enum class SoundCue(val assetPath: String) {
    BAP_SOFT("sounds/bap_soft.wav"),
    BAP_HARD("sounds/bap_hard.wav"),
    WAFT_WHOOSH("sounds/waft_whoosh.wav"),
    POP("sounds/balloon_pop.wav"),
    DEFLATE("sounds/balloon_deflate.wav"),
    SPAWN("sounds/balloon_spawn.wav"),
    OFFSCREEN_PING("sounds/offscreen_ping.wav"),
    WALL_BOOP("sounds/wall_boop.wav")
}

/**
 * Loads mono PCM spatial sound effects into an Android SoundPool configured with
 * CONTENT_TYPE_SONIFICATION + USAGE_ASSISTANCE_SONIFICATION and plays them at exact
 * 3D world locations via Jetpack SceneCore SpatialSoundPool.
 */
class SpatialSoundManager(
    private val context: Context,
    private val session: Session?
) {
    companion object {
        private const val TAG = "SpatialSoundManager"
        private const val EMITTER_POOL_SIZE = 8
    }

    private val soundPool: SoundPool = SoundPool.Builder()
        .setMaxStreams(12)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .build()
        )
        .build()

    private val soundIds = mutableMapOf<SoundCue, Int>()
    private val loadedIds = mutableSetOf<Int>()
    private val emitterPool = mutableListOf<Entity>()
    private var emitterCursor = 0

    init {
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) {
                loadedIds.add(sampleId)
            }
        }
        for (cue in SoundCue.entries) {
            runCatching {
                context.assets.openFd(cue.assetPath).use { afd ->
                    soundIds[cue] = soundPool.load(afd, 1)
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to load sound ${cue.assetPath}", err)
            }
        }
        val xrSession = session
        if (xrSession != null) {
            repeat(EMITTER_POOL_SIZE) { idx ->
                runCatching {
                    val emitter = Entity.create(xrSession, "sound_emitter_$idx", Pose.Identity)
                    emitter.parent = xrSession.scene.activitySpace
                    emitterPool.add(emitter)
                }
            }
        }
    }

    fun playAtEntity(
        cue: SoundCue,
        entity: Entity?,
        volume: Float = 1.0f,
        rate: Float = 1.0f
    ) {
        val sampleId = soundIds[cue] ?: return
        if (sampleId !in loadedIds) return
        val clampedRate = rate.coerceIn(0.5f, 2.0f)
        val clampedVol = volume.coerceIn(0.05f, 1.0f)

        val xrSession = session
        if (xrSession != null &&
            entity != null &&
            !entity.isDisposed &&
            xrSession.scene.spatialCapabilities.contains(SpatialCapability.SPATIAL_AUDIO)
        ) {
            runCatching {
                SpatialSoundPool.play(
                    xrSession,
                    soundPool,
                    sampleId,
                    PointSourceParams(),
                    entity,
                    clampedVol,
                    1,
                    0,
                    clampedRate
                )
            }.onFailure {
                soundPool.play(sampleId, clampedVol, clampedVol, 1, 0, clampedRate)
            }
        } else {
            soundPool.play(sampleId, clampedVol, clampedVol, 1, 0, clampedRate)
        }
    }

    fun playAtPosition(
        cue: SoundCue,
        worldPos: Vec3,
        volume: Float = 1.0f,
        rate: Float = 1.0f
    ) {
        val emitter = nextEmitter(worldPos)
        playAtEntity(cue, emitter, volume, rate)
    }

    private fun nextEmitter(pos: Vec3): Entity? {
        if (emitterPool.isEmpty()) return null
        val entity = emitterPool[emitterCursor % emitterPool.size]
        emitterCursor++
        if (!entity.isDisposed) {
            entity.setPose(Pose(Vector3(pos.x, pos.y, pos.z), Quaternion.Identity))
        }
        return entity
    }

    fun release() {
        soundPool.release()
        emitterPool.forEach { entity ->
            runCatching {
                if (!entity.isDisposed) {
                    entity.parent = null
                }
            }
        }
        emitterPool.clear()
    }
}
