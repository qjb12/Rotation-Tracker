package com.example.rotationtracker

/**
 * A single accel+gyro reading. Accel is in m/s^2, gyro is in deg/s.
 * tMs is elapsed time in milliseconds since the first sample in the trace.
 */
data class ImuSample(
    val tMs: Long,
    val ax: Float,
    val ay: Float,
    val az: Float,
    val gx: Float,
    val gy: Float,
    val gz: Float
)
