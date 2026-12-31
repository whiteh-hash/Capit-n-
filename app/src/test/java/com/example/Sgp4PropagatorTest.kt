package com.example

import com.example.godseye.GpElements
import com.example.godseye.Sgp4Propagator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Sgp4PropagatorTest {

    @Test
    fun `matches Vallado AIAA 2006-6753 near-earth test vector for Vanguard 1 (NORAD 00005)`() {
        // Official TLE from Vallado et al. (AIAA 2006-6753) verification suite:
        // 1 00005U 58002B   00179.78495062  .00000023  00000-0  28098-4 0  4753
        // 2 00005  34.2682 348.7242 1859667 331.7664  19.3264 10.82419157413667
        // Day 179 of 2000 (leap year) = June 27, 2000; 0.78495062 d = 18:50:19.733568 UTC
        val vanguard = GpElements(
            epochIso = "2000-06-27T18:50:19.733568",
            meanMotionRevPerDay = 10.82419157,
            eccentricity = 0.1859667,
            inclinationDeg = 34.2682,
            raanDeg = 348.7242,
            argPericenterDeg = 331.7664,
            meanAnomalyDeg = 19.3264,
            bstar = 0.000028098
        )

        // Expected TEME state at t = 0 min from Vallado AIAA 2006-6753 (WGS-72):
        // r = [7022.46529266, -1400.08296755, 0.03995155] km
        val state0 = Sgp4Propagator.propagateTeme(vanguard, 0.0)
        assertNotNull(state0)
        assertEquals(7022.465, state0!!.rxKm, 0.5)
        assertEquals(-1400.083, state0.ryKm, 0.5)
        assertEquals(0.040, state0.rzKm, 0.5)

        // Expected TEME state at t = 360 min from Vallado AIAA 2006-6753 (WGS-72):
        // r = [-7154.03120202, -3783.17682504, -3536.19412294] km
        val state360 = Sgp4Propagator.propagateTeme(vanguard, 360.0)
        assertNotNull(state360)
        assertEquals(-7154.031, state360!!.rxKm, 1.0)
        assertEquals(-3783.177, state360.ryKm, 1.0)
        assertEquals(-3536.194, state360.rzKm, 1.0)
    }

    @Test
    fun `propagates realistic ISS geodetic latitude longitude and altitude`() {
        val iss = GpElements(
            epochIso = "2026-12-31T12:00:00.000000",
            meanMotionRevPerDay = 15.495,
            eccentricity = 0.0005,
            inclinationDeg = 51.64,
            raanDeg = 120.0,
            argPericenterDeg = 45.0,
            meanAnomalyDeg = 30.0,
            bstar = 0.00012
        )
        val epochMs = 1798718400_000L // 2026-12-31T12:00:00Z
        val pos = Sgp4Propagator.propagateAt(iss, epochMs + 20 * 60_000L)
        assertNotNull(pos)
        assertTrue("ISS lat ${pos!!.latDeg} should stay within inclination bound", abs(pos.latDeg) <= 52.0)
        assertTrue("ISS lon ${pos.lonDeg} should be normalized", pos.lonDeg in -180.0..180.0)
        assertTrue("ISS alt ${pos.altitudeKm} km should be realistic LEO", pos.altitudeKm in 380.0..450.0)
        assertTrue("ISS speed ${pos.speedKmPerSec} km/s should be realistic LEO", pos.speedKmPerSec in 7.3..7.9)
    }

    @Test
    fun `rejects deep-space and invalid elements without inventing positions`() {
        val geo = GpElements(
            epochIso = "2026-12-31T12:00:00",
            meanMotionRevPerDay = 1.0027, // ~24h period -> deep-space
            eccentricity = 0.0001,
            inclinationDeg = 0.05,
            raanDeg = 0.0,
            argPericenterDeg = 0.0,
            meanAnomalyDeg = 0.0,
            bstar = 0.0
        )
        assertNull(Sgp4Propagator.propagateAt(geo, 1798718400_000L))

        val badEpoch = geo.copy(epochIso = "invalid", meanMotionRevPerDay = 15.5)
        assertNull(Sgp4Propagator.propagateAt(badEpoch, 1798718400_000L))
    }
}
