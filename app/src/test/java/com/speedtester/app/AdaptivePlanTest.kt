package com.speedtester.app

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import kotlin.random.Random

class AdaptivePlanTest {
    private fun nativeRequired() {
        val result = NativeThroughput.adaptivePlan(4, 1000, null, 60.0, false, 4, 4, 20, 0)
        if (System.getProperty("speedtester.requireNative") == "true") assertNotNull(result)
        else assumeNotNull(result)
    }

    @Test fun exactNativeRampDecisionsMatchKotlinAcrossBoundedSamples() {
        nativeRequired()
        val random = Random(2031)
        val values = listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 50.0, 80.0, 100.0, 100.0 * (1.0 + StreamScaling.GROWTH_THRESHOLD))
        repeat(5000) {
            val target = random.nextInt(4, 17)
            val elapsed = random.nextLong(0, 9000)
            val previous = values.random(random)
            val latest = values.filterNotNull().random(random)
            val upload = random.nextBoolean()
            val launched = random.nextInt(4, 21)
            val active = random.nextInt(0, launched + 1)
            val plateau = random.nextInt(0, 6)
            val expected = StreamScaling.planKotlin(target, elapsed, previous, latest, upload, active, launched, 20, plateau)
            val actual = NativeThroughput.adaptivePlan(target, elapsed, previous, latest, upload, active, launched, 20, plateau)
            assertNotNull(actual)
            assertEquals(expected.copy(usedRust = true), actual)
        }
        assertNull(NativeThroughput.adaptivePlan(17, 1000, null, 60.0, false, 4, 4, 20, 0))
        assertNull(NativeThroughput.adaptivePlan(4, -1, null, 60.0, false, 4, 4, 20, 0))
    }

    @Test fun noPrematurePlateauWhenNewWorkersAreLaunched() {
        val plan = StreamScaling.plan(4, 1000, 30.0, 30.0, false, 4, 4, 20, 5)
        assertEquals(4, plan.added)
        assertEquals(4, plan.replacements)
        assertFalse(plan.settled)
        assertEquals(0, plan.plateau)
    }
}
