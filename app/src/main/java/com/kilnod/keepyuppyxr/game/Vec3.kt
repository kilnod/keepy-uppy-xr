package com.kilnod.keepyuppyxr.game

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight pure-Kotlin 3D vector and quaternion math so the physics and FOV
 * simulation can run and be unit-tested independently of Android runtime classes.
 */
data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Float) = Vec3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z

    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x
    )

    fun lengthSq(): Float = x * x + y * y + z * z
    fun length(): Float = sqrt(lengthSq())

    fun normalized(): Vec3 {
        val len = length()
        return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else ZERO
    }

    fun horizontalLength(): Float = sqrt(x * x + z * z)

    fun clampedMagnitude(maxLen: Float): Vec3 {
        val lenSq = lengthSq()
        return if (lenSq > maxLen * maxLen && lenSq > 1e-12f) {
            this * (maxLen / sqrt(lenSq))
        } else {
            this
        }
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val DOWN = Vec3(0f, -1f, 0f)
        val FORWARD = Vec3(0f, 0f, -1f)
        val RIGHT = Vec3(1f, 0f, 0f)

        fun lerp(a: Vec3, b: Vec3, t: Float): Vec3 {
            val u = t.coerceIn(0f, 1f)
            return Vec3(
                a.x + (b.x - a.x) * u,
                a.y + (b.y - a.y) * u,
                a.z + (b.z - a.z) * u
            )
        }
    }
}

data class Quat(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f, val w: Float = 1f) {
    fun normalized(): Quat {
        val mag = sqrt(x * x + y * y + z * z + w * w)
        return if (mag > 1e-6f) Quat(x / mag, y / mag, z / mag, w / mag) else IDENTITY
    }

    fun conjugate(): Quat = Quat(-x, -y, -z, w)

    operator fun times(o: Quat): Quat = Quat(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z
    )

    fun rotate(v: Vec3): Vec3 {
        val qv = Vec3(x, y, z)
        val t = qv.cross(v) * 2f
        return v + (t * w) + qv.cross(t)
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)

        fun fromAxisAngle(axis: Vec3, radians: Float): Quat {
            val n = axis.normalized()
            if (n.lengthSq() < 1e-6f) return IDENTITY
            val half = radians * 0.5f
            val s = sin(half)
            return Quat(n.x * s, n.y * s, n.z * s, cos(half)).normalized()
        }

        fun fromEulerYXZ(yawRad: Float, pitchRad: Float, rollRad: Float): Quat {
            val qY = fromAxisAngle(Vec3.UP, yawRad)
            val qX = fromAxisAngle(Vec3.RIGHT, pitchRad)
            val qZ = fromAxisAngle(Vec3(0f, 0f, 1f), rollRad)
            return (qY * qX * qZ).normalized()
        }

        fun fromToRotation(from: Vec3, to: Vec3): Quat {
            val a = from.normalized()
            val b = to.normalized()
            val dot = a.dot(b).coerceIn(-1f, 1f)
            if (dot > 0.9999f) return IDENTITY
            if (dot < -0.9999f) {
                val ortho = if (kotlin.math.abs(a.x) < 0.9f) Vec3.RIGHT else Vec3.UP
                return fromAxisAngle(a.cross(ortho), Math.PI.toFloat())
            }
            val axis = a.cross(b)
            val angle = acos(dot)
            return fromAxisAngle(axis, angle)
        }
    }
}
