package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

class OrientationEstimatorTest {

    @Test
    fun `static samples stay close to the initial orientation`() {
        val samples = (0 until 10).map { i ->
            ImuSample(tMs = i * 20L, ax = 5.69f, ay = 4.92f, az = -5.90f, gx = 0.01f, gy = 0.01f, gz = 0.01f)
        }

        val matrices = OrientationEstimator.estimate(samples)

        assertEquals(samples.size, matrices.size)
        val first = matrices.first()
        val last = matrices.last()
        for (i in 0 until 9) {
            assertEquals("matrix component $i drifted while sensor was static", first[i], last[i], 0.01f)
        }
    }

    @Test
    fun `rotation matrices stay orthonormal after integration`() {
        val samples = (0 until 30).map { i ->
            ImuSample(tMs = i * 20L, ax = 0.5f, ay = 9.7f, az = 0.2f, gx = 90f, gy = 10f, gz = -20f)
        }

        val matrices = OrientationEstimator.estimate(samples)
        val r = matrices.last()

        val col0 = floatArrayOf(r[0], r[3], r[6])
        val col1 = floatArrayOf(r[1], r[4], r[7])
        val lenCol0 = kotlin.math.sqrt(col0[0] * col0[0] + col0[1] * col0[1] + col0[2] * col0[2])
        val lenCol1 = kotlin.math.sqrt(col1[0] * col1[0] + col1[1] * col1[1] + col1[2] * col1[2])
        val dotCol01 = col0[0] * col1[0] + col0[1] * col1[1] + col0[2] * col1[2]

        assertEquals(1f, lenCol0, 0.01f)
        assertEquals(1f, lenCol1, 0.01f)
        assertEquals(0f, abs(dotCol01), 0.01f)
    }

    @Test
    fun `recovers from a large drift instead of getting stuck near a flip`() {
        // A burst of fast gyro rotation with the sensor under real (non-gravity)
        // acceleration -- accel-based correction is low-confidence here, so the
        // integrated drift is left to overshoot to ~170 degrees before the burst ends.
        val burst = (0 until 25).map { i ->
            ImuSample(tMs = i * 20L, ax = 0f, ay = 0f, az = 20f, gx = 340f, gy = 0f, gz = 0f)
        }
        // A long settle period back at rest (pure gravity, no rotation) should let the
        // corrector recover, not converge to the nearby-but-wrong flipped equilibrium.
        // The correction rate is deliberately gentle (a per-second gain, not a quick
        // snap), so recovering from a ~170 deg drift takes several real seconds.
        val settle = (0 until 500).map { i ->
            ImuSample(tMs = 500L + i * 20L, ax = 0f, ay = 0f, az = 9.81f, gx = 0f, gy = 0f, gz = 0f)
        }

        val matrices = OrientationEstimator.estimate(burst + settle)
        val last = matrices.last()

        // r[4] is the world Y-component of the belt's normal -- this should have
        // recovered back toward "right side up" (close to +1), not gotten stuck
        // negative (flipped) the way the old sin(error)-based correction did.
        assertEquals(true, last[4] > 0.9f)
    }

    @Test
    fun `from the gyro alone, a misleading accelerometer changes nothing`() {
        // Speeding up steadily to 180 deg/s over a second: 90 degrees about x. The accelerometer
        // reads 1 g along y throughout, which would drag the levelled estimate off.
        val samples = (0..100).map { i ->
            ImuSample(tMs = i * 10L, ax = 0f, ay = 9.81f, az = 0f, gx = 1.8f * i, gy = 0f, gz = 0f)
        }

        val matrices = OrientationEstimator.fromGyro(samples)

        assertEquals(samples.size, matrices.size)
        val expected = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
        for (i in 0 until 9) assertEquals("component $i", expected[i], matrices.last()[i], 1e-3f)
    }
}
