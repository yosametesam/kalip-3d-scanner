package com.kalip3d.scanner.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.cos
import kotlin.math.sin

/**
 * Estimates handheld 6DoF camera-to-world pose around an object center by fusing
 * Android's hardware rotation vector (gyroscope + accelerometer + magnetometer)
 * with object-orbit distance anchoring from the depth sensor.
 */
class ImuPoseTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

    private val rotationMatrix = FloatArray(9).apply {
        this[0] = 1f; this[4] = 1f; this[8] = 1f
    }
    private val referenceInvRotation = FloatArray(9).apply {
        this[0] = 1f; this[4] = 1f; this[8] = 1f
    }
    @Volatile
    private var hasReference = false
    @Volatile
    private var orbitDistanceMeters = 0.45f
    private var velocityX = 0f
    private var velocityY = 0f
    private var velocityZ = 0f
    private var lastAccelNs = 0L

    fun start(initialOrbitMeters: Float = 0.45f) {
        orbitDistanceMeters = initialOrbitMeters
        hasReference = false
        velocityX = 0f; velocityY = 0f; velocityZ = 0f
        lastAccelNs = 0L
        rotationSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        accelSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
    }

    fun updateMeasuredDistance(medianDepthMeters: Float) {
        if (medianDepthMeters in 0.15f..2.50f) {
            orbitDistanceMeters = orbitDistanceMeters * 0.8f + medianDepthMeters * 0.2f
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                if (!hasReference) {
                    // Store transpose (inverse) of initial orientation so scanning starts facing -Z -> +Z
                    referenceInvRotation[0] = rotationMatrix[0]; referenceInvRotation[1] = rotationMatrix[3]; referenceInvRotation[2] = rotationMatrix[6]
                    referenceInvRotation[3] = rotationMatrix[1]; referenceInvRotation[4] = rotationMatrix[4]; referenceInvRotation[5] = rotationMatrix[7]
                    referenceInvRotation[6] = rotationMatrix[2]; referenceInvRotation[7] = rotationMatrix[5]; referenceInvRotation[8] = rotationMatrix[8]
                    hasReference = true
                }
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (lastAccelNs > 0L) {
                    val dt = ((event.timestamp - lastAccelNs) * 1e-9f).coerceIn(0f, 0.05f)
                    // High-pass damped velocity for slight micro-translation tracking
                    velocityX = (velocityX + event.values[0] * dt) * 0.90f
                    velocityY = (velocityY + event.values[1] * dt) * 0.90f
                    velocityZ = (velocityZ + event.values[2] * dt) * 0.90f
                }
                lastAccelNs = event.timestamp
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * Returns a row-major 4x4 camera-to-world pose matrix positioned on an object-centered orbit
     * shell at the measured ToF/stereo distance looking toward the object origin (0, 0, 0).
     */
    fun currentCameraToWorld4x4(): FloatArray {
        if (!hasReference) {
            return lookAtCameraToWorld(0f, 0f, -orbitDistanceMeters, 0f, 0f, 0f)
        }
        // Relative rotation R_rel = R_curr * R_ref^T
        val r = FloatArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                r[row * 3 + col] =
                    rotationMatrix[row * 3] * referenceInvRotation[col] +
                        rotationMatrix[row * 3 + 1] * referenceInvRotation[3 + col] +
                        rotationMatrix[row * 3 + 2] * referenceInvRotation[6 + col]
            }
        }
        // Camera looks along +Z in camera space, so camera position sits at -R_rel * [0, 0, d]^T
        val tx = -r[2] * orbitDistanceMeters
        val ty = -r[5] * orbitDistanceMeters
        val tz = -r[8] * orbitDistanceMeters

        return floatArrayOf(
            r[0], r[1], r[2], tx,
            r[3], r[4], r[5], ty,
            r[6], r[7], r[8], tz,
            0f, 0f, 0f, 1f
        )
    }

    companion object {
        /**
         * Builds a row-major 4x4 camera-to-world matrix with camera at (eyeX, eyeY, eyeZ)
         * looking along +Z_cam toward (targetX, targetY, targetZ) with Y-up world convention.
         */
        fun lookAtCameraToWorld(
            eyeX: Float, eyeY: Float, eyeZ: Float,
            targetX: Float, targetY: Float, targetZ: Float
        ): FloatArray {
            var fx = targetX - eyeX
            var fy = targetY - eyeY
            var fz = targetZ - eyeZ
            val fLen = kotlin.math.sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-6f)
            fx /= fLen; fy /= fLen; fz /= fLen

            // Right = normalize(cross(worldUp, forward)) so camera +X points right when looking +Z
            var rx = 1f * fz - 0f * fy
            var ry = 0f * fx - 0f * fz
            var rz = 0f * fy - 1f * fx
            val rLen = kotlin.math.sqrt(rx * rx + ry * ry + rz * rz)
            if (rLen < 1e-5f) {
                rx = 1f; ry = 0f; rz = 0f
            } else {
                rx /= rLen; ry /= rLen; rz /= rLen
            }

            // Camera +Y points down in standard image coordinates (v increases downward)
            val ux = fy * rz - fz * ry
            val uy = fz * rx - fx * rz
            val uz = fx * ry - fy * rx

            return floatArrayOf(
                rx, ux, fx, eyeX,
                ry, uy, fy, eyeY,
                rz, uz, fz, eyeZ,
                0f, 0f, 0f, 1f
            )
        }

        fun orbitPose(azimuthRad: Float, elevationRad: Float, radiusMeters: Float): FloatArray {
            val cosEl = cos(elevationRad)
            val ex = radiusMeters * cosEl * sin(azimuthRad)
            val ey = radiusMeters * sin(elevationRad)
            val ez = -radiusMeters * cosEl * cos(azimuthRad)
            return lookAtCameraToWorld(ex, ey, ez, 0f, 0f, 0f)
        }
    }
}
