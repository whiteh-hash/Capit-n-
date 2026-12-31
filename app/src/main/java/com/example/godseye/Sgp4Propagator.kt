package com.example.godseye

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Orbital GP/OMM elements as published by CelesTrak (GROUP=stations, FORMAT=json).
 */
data class GpElements(
    val epochIso: String,
    val meanMotionRevPerDay: Double,
    val eccentricity: Double,
    val inclinationDeg: Double,
    val raanDeg: Double,
    val argPericenterDeg: Double,
    val meanAnomalyDeg: Double,
    val bstar: Double
)

/**
 * Geodetic sub-satellite point in WGS-84 coordinates produced by real SGP4 propagation.
 */
data class SatellitePosition(
    val latDeg: Double,
    val lonDeg: Double,
    val altitudeKm: Double,
    val speedKmPerSec: Double
)

/**
 * Pure-Kotlin implementation of the AIAA 2006-6753 (Vallado et al.) near-Earth SGP4 propagator
 * using WGS-72 orbital constants and TEME -> ECEF -> WGS-84 geodetic conversion.
 *
 * Strictly returns `null` for deep-space orbits (period >= 225 min), invalid GP elements,
 * or decayed orbits — never approximates or fabricates positions.
 */
object Sgp4Propagator {
    // WGS-72 constants used by standard NORAD SGP4.
    private const val MU = 398600.8
    private const val RADIUS_EARTH_KM = 6378.135
    private const val J2 = 0.001082616
    private const val J3 = -0.00000253881
    private const val J4 = -0.00000165597
    private const val J3OJ2 = J3 / J2
    private val XKE = 60.0 / sqrt(RADIUS_EARTH_KM * RADIUS_EARTH_KM * RADIUS_EARTH_KM / MU)
    private val VKMPERSEC = RADIUS_EARTH_KM * XKE / 60.0

    // WGS-84 ellipsoid constants for ECEF -> geodetic lat/lon/alt conversion.
    private const val WGS84_A_KM = 6378.137
    private const val WGS84_F = 1.0 / 298.257223563
    private const val WGS84_E2 = 2.0 * WGS84_F - WGS84_F * WGS84_F

    private const val TWO_PI = 2.0 * PI
    private const val DEG2RAD = PI / 180.0
    private const val RAD2DEG = 180.0 / PI
    private const val XPDOTP = 1440.0 / TWO_PI
    private const val X2O3 = 2.0 / 3.0
    private const val S_STD = 78.0 / RADIUS_EARTH_KM + 1.0
    private val QZMS2T = ((120.0 - 78.0) / RADIUS_EARTH_KM).pow(4.0)

    private val ISO_EPOCH_REGEX = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2}(?:\.\d+)?)(?:Z|[+-]00:?00)?$"""
    )

    data class TemeState(
        val rxKm: Double,
        val ryKm: Double,
        val rzKm: Double,
        val vxKmPerSec: Double,
        val vyKmPerSec: Double,
        val vzKmPerSec: Double
    )

    /**
     * Propagates [elements] to [utcTimeMillis] and returns the geodetic WGS-84 position,
     * or `null` if the elements are invalid, deep-space, or the orbit has decayed.
     */
    fun propagateAt(elements: GpElements, utcTimeMillis: Long): SatellitePosition? {
        val epochJd = parseIsoEpochToJdUtc(elements.epochIso) ?: return null
        val targetJd = unixMillisToJdUtc(utcTimeMillis)
        val tsinceMin = (targetJd - epochJd) * 1440.0
        val teme = propagateTeme(elements, tsinceMin) ?: return null
        return temeToGeodetic(teme, targetJd)
    }

    /**
     * Computes real SGP4 ground-track positions centered on [centerUtcMillis].
     * Strictly skips any invalid/decayed sample without fabricating points.
     */
    fun computeGroundTrack(
        elements: GpElements,
        centerUtcMillis: Long,
        halfSpanMinutes: Int = 47,
        stepMinutes: Int = 2
    ): List<SatellitePosition> {
        val safeStep = stepMinutes.coerceAtLeast(1)
        val points = mutableListOf<SatellitePosition>()
        var m = -halfSpanMinutes
        while (m <= halfSpanMinutes) {
            val t = centerUtcMillis + m * 60_000L
            propagateAt(elements, t)?.let { points += it }
            m += safeStep
        }
        return points
    }

    /**
     * Computes true initial forward azimuth (0..360 deg, 0=North, 90=East) from (lat1,lon1) to (lat2,lon2).
     */
    fun computeBearingDeg(lat1Deg: Double, lon1Deg: Double, lat2Deg: Double, lon2Deg: Double): Double {
        val phi1 = lat1Deg * DEG2RAD
        val phi2 = lat2Deg * DEG2RAD
        val dLam = (lon2Deg - lon1Deg) * DEG2RAD
        val y = sin(dLam) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLam)
        val deg = atan2(y, x) * RAD2DEG
        return (deg + 360.0) % 360.0
    }

    /**
     * Propagates [elements] by [tsinceMinutes] from epoch and returns TEME position/velocity (km, km/s).
     */
    fun propagateTeme(elements: GpElements, tsinceMinutes: Double): TemeState? {
        if (!tsinceMinutes.isFinite()) return null
        val nRevDay = elements.meanMotionRevPerDay
        val ecco = elements.eccentricity
        val inclo = elements.inclinationDeg * DEG2RAD
        val nodeo = elements.raanDeg * DEG2RAD
        val argpo = elements.argPericenterDeg * DEG2RAD
        val mo = elements.meanAnomalyDeg * DEG2RAD
        val bstar = elements.bstar

        if (!nRevDay.isFinite() || nRevDay <= 0.0) return null
        if (!ecco.isFinite() || ecco < 0.0 || ecco >= 0.999) return null
        if (!inclo.isFinite() || !nodeo.isFinite() || !argpo.isFinite() || !mo.isFinite() || !bstar.isFinite()) {
            return null
        }

        // Convert mean motion (rev/day) to rad/min and remove Kozai's secular perturbation (initl).
        val noKozai = nRevDay / XPDOTP
        val cosio = cos(inclo)
        val sinio = sin(inclo)
        val cosio2 = cosio * cosio
        val x3thm1 = 3.0 * cosio2 - 1.0
        val eccsq = ecco * ecco
        val omeosq = 1.0 - eccsq
        val rteosq = sqrt(omeosq)

        val a1 = (XKE / noKozai).pow(X2O3)
        val d1 = 0.75 * J2 * x3thm1 / (rteosq * omeosq)
        var del = d1 / (a1 * a1)
        val ao = a1 * (1.0 - del * (0.5 * X2O3 + del * (1.0 + (134.0 / 81.0) * del)))
        val delo = d1 / (ao * ao)
        val noUnkozai = noKozai / (1.0 + delo)
        val aodp = (XKE / noUnkozai).pow(X2O3)

        // Near-Earth SGP4 only (period < 225 min).
        if (!noUnkozai.isFinite() || noUnkozai <= 0.0 || (TWO_PI / noUnkozai) >= 225.0) {
            return null
        }

        // Check perigee height for simplified drag equations and s-parameter scaling.
        val isimp = if ((aodp * (1.0 - ecco)) < (220.0 / RADIUS_EARTH_KM + 1.0)) 1 else 0
        val perige = (aodp * (1.0 - ecco) - 1.0) * RADIUS_EARTH_KM
        var sfour = S_STD
        var qzms24 = QZMS2T
        if (perige < 156.0) {
            val sTemp = if (perige < 98.0) 20.0 else perige - 78.0
            qzms24 = ((120.0 - sTemp) / RADIUS_EARTH_KM).pow(4.0)
            sfour = sTemp / RADIUS_EARTH_KM + 1.0
        }

        val pinvsq = 1.0 / (aodp * aodp * omeosq * omeosq)
        val tsi = 1.0 / (aodp - sfour)
        val eta = aodp * ecco * tsi
        val etasq = eta * eta
        val eeta = ecco * eta
        val psisq = abs(1.0 - etasq)
        val coef = qzms24 * tsi.pow(4.0)
        val coef1 = coef / psisq.pow(3.5)

        val cc2 = coef1 * noUnkozai * (
            aodp * (1.0 + 1.5 * etasq + eeta * (4.0 + etasq)) +
                0.375 * J2 * tsi / psisq * x3thm1 * (8.0 + 3.0 * etasq * (8.0 + etasq))
            )
        val cc1 = bstar * cc2
        val cc3 = if (ecco > 1.0e-4) {
            -2.0 * coef * tsi * J3OJ2 * noUnkozai * sinio / ecco
        } else {
            0.0
        }
        val x1mth2 = 1.0 - cosio2
        val cc4 = 2.0 * noUnkozai * coef1 * aodp * omeosq * (
            eta * (2.0 + 0.5 * etasq) + ecco * (0.5 + 2.0 * etasq) -
                J2 * tsi / (aodp * psisq) * (
                    -3.0 * x3thm1 * (1.0 - 2.0 * eeta + etasq * (1.5 - 0.5 * eeta)) +
                        0.75 * x1mth2 * (2.0 * etasq - eeta * (1.0 + etasq)) * cos(2.0 * argpo)
                    )
            )
        val cc5 = 2.0 * coef1 * aodp * omeosq * (1.0 + 2.75 * (etasq + eeta) + eeta * etasq)

        val cosio4 = cosio2 * cosio2
        val temp1 = 1.5 * J2 * pinvsq * noUnkozai
        val temp2 = 0.5 * temp1 * J2 * pinvsq
        val temp3 = -0.46875 * J4 * pinvsq * pinvsq * noUnkozai

        val mdot = noUnkozai + 0.5 * temp1 * rteosq * x3thm1 +
            0.0625 * temp2 * rteosq * (13.0 - 78.0 * cosio2 + 137.0 * cosio4)
        val argpdot = -0.5 * temp1 * (1.0 - 5.0 * cosio2) +
            0.0625 * temp2 * (7.0 - 114.0 * cosio2 + 395.0 * cosio4) +
            temp3 * (3.0 - 36.0 * cosio2 + 49.0 * cosio4)
        val xhdot1 = -temp1 * cosio
        val nodedot = xhdot1 + (0.5 * temp2 * (4.0 - 19.0 * cosio2) +
            2.0 * temp3 * (3.0 - 7.0 * cosio2)) * cosio

        val omgcof = bstar * cc3 * cos(argpo)
        val xmcof = if (ecco > 1.0e-4) -X2O3 * coef * bstar / eeta else 0.0
        val nodecf = 3.5 * omeosq * xhdot1 * cc1
        val t2cof = 1.5 * cc1

        // Guard against singularity near 180 deg inclination (Vallado 2006).
        val xlcof = if (abs(cosio + 1.0) > 1.5e-12) {
            -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / (1.0 + cosio)
        } else {
            -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / 1.5e-12
        }
        val aycof = -0.5 * J3OJ2 * sinio
        val delmo = (1.0 + eta * cos(mo)).pow(3.0)
        val sinmao = sin(mo)
        val x7thm1 = 7.0 * cosio2 - 1.0

        var d2 = 0.0
        var d3 = 0.0
        var d4 = 0.0
        var t3cof = 0.0
        var t4cof = 0.0
        var t5cof = 0.0
        if (isimp != 1) {
            val cc1sq = cc1 * cc1
            d2 = 4.0 * aodp * tsi * cc1sq
            val temp = d2 * tsi * cc1 / 3.0
            d3 = (17.0 * aodp + sfour) * temp
            d4 = 0.5 * temp * aodp * tsi * (221.0 * aodp + 31.0 * sfour) * cc1
            t3cof = d2 + 2.0 * cc1sq
            t4cof = 0.25 * (3.0 * d3 + cc1 * (12.0 * d2 + 10.0 * cc1sq))
            t5cof = 0.2 * (3.0 * d4 + 12.0 * cc1 * d3 + 6.0 * d2 * d2 + 15.0 * cc1sq * (2.0 * d2 + cc1sq))
        }

        // --- Update for secular gravity and atmospheric drag ---
        val xmdf = mo + mdot * tsinceMinutes
        val argpdf = argpo + argpdot * tsinceMinutes
        val nodedf = nodeo + nodedot * tsinceMinutes
        var argpm = argpdf
        var mm = xmdf
        val t2 = tsinceMinutes * tsinceMinutes
        val nodem = nodedf + nodecf * t2
        var tempa = 1.0 - cc1 * tsinceMinutes
        var tempe = bstar * cc4 * tsinceMinutes
        var templ = t2cof * t2

        if (isimp != 1) {
            val delomg = omgcof * tsinceMinutes
            val delmtemp = 1.0 + eta * cos(xmdf)
            val delm = xmcof * (delmtemp * delmtemp * delmtemp - delmo)
            val temp = delomg + delm
            mm = xmdf + temp
            argpm = argpdf - temp
            val t3 = t2 * tsinceMinutes
            val t4 = t3 * tsinceMinutes
            tempa = tempa - d2 * t2 - d3 * t3 - d4 * t4
            tempe = tempe + bstar * cc5 * (sin(mm) - sinmao)
            templ = templ + t3cof * t3 + t4 * (t4cof + tsinceMinutes * t5cof)
        }

        val a = aodp * tempa * tempa
        var e = ecco - tempe
        val xl = mm + argpm + nodem + noUnkozai * templ

        if (!a.isFinite() || a <= 0.0) return null
        if (e >= 1.0 || e < -0.001) return null
        if (e < 1.0e-6) e = 1.0e-6

        val beta = sqrt(1.0 - e * e)
        val xn = XKE / a.pow(1.5)

        // --- Long-period periodics ---
        val axnl = e * cos(argpm)
        val tempLp = 1.0 / (a * beta * beta)
        val aynl = e * sin(argpm) + tempLp * aycof
        val xlt = xl + tempLp * xlcof * axnl

        // --- Solve Kepler's equation via Newton-Raphson ---
        val u = normalizeTwoPi(xlt - nodem)
        var eo1 = u
        var tem5 = 9999.9
        var ktr = 1
        var sineo1 = 0.0
        var coseo1 = 1.0
        while (abs(tem5) >= 1.0e-12 && ktr <= 10) {
            sineo1 = sin(eo1)
            coseo1 = cos(eo1)
            tem5 = 1.0 - coseo1 * axnl - sineo1 * aynl
            tem5 = (u - aynl * coseo1 + axnl * sineo1 - eo1) / tem5
            if (abs(tem5) >= 0.95) {
                tem5 = if (tem5 > 0.0) 0.95 else -0.95
            }
            eo1 += tem5
            ktr++
        }

        // --- Short-period preliminary quantities ---
        val ecose = axnl * coseo1 + aynl * sineo1
        val esine = axnl * sineo1 - aynl * coseo1
        val el2 = axnl * axnl + aynl * aynl
        val pl = a * (1.0 - el2)
        if (pl < 0.0) return null

        val rl = a * (1.0 - ecose)
        val rdotl = sqrt(a) * esine / rl
        val rvdotl = sqrt(pl) / rl
        val betal = sqrt(1.0 - el2)
        val tempSp = esine / (1.0 + betal)
        val sinu = a / rl * (sineo1 - aynl - axnl * tempSp)
        val cosu = a / rl * (coseo1 - axnl + aynl * tempSp)
        val su = atan2(sinu, cosu)
        val sin2u = (cosu + cosu) * sinu
        val cos2u = 1.0 - 2.0 * sinu * sinu
        val tempS = 1.0 / pl
        val temp1S = 0.5 * J2 * tempS
        val temp2S = temp1S * tempS

        // --- Update for short-period periodics ---
        val mrt = rl * (1.0 - 1.5 * temp2S * betal * x3thm1) + 0.5 * temp1S * x1mth2 * cos2u
        val suCorr = su - 0.25 * temp2S * x7thm1 * sin2u
        val xnodeCorr = nodem + 1.5 * temp2S * cosio * sin2u
        val xincCorr = inclo + 1.5 * temp2S * cosio * sinio * cos2u
        val mvt = rdotl - xn * temp1S * x1mth2 * sin2u / XKE
        val rvdot = rvdotl + xn * temp1S * (x1mth2 * cos2u + 1.5 * x3thm1) / XKE

        // Decayed orbit guard.
        if (mrt < 1.0) return null

        // --- Orientation vectors (TEME) ---
        val sinsu = sin(suCorr)
        val cossu = cos(suCorr)
        val snod = sin(xnodeCorr)
        val cnod = cos(xnodeCorr)
        val sini = sin(xincCorr)
        val cosi = cos(xincCorr)

        val xmx = -snod * cosi
        val xmy = cnod * cosi
        val ux = xmx * sinsu + cnod * cossu
        val uy = xmy * sinsu + snod * cossu
        val uz = sini * sinsu
        val vx = xmx * cossu - cnod * sinsu
        val vy = xmy * cossu - snod * sinsu
        val vz = sini * cossu

        val rxKm = mrt * ux * RADIUS_EARTH_KM
        val ryKm = mrt * uy * RADIUS_EARTH_KM
        val rzKm = mrt * uz * RADIUS_EARTH_KM
        val vxKmS = (mvt * ux + rvdot * vx) * VKMPERSEC
        val vyKmS = (mvt * uy + rvdot * vy) * VKMPERSEC
        val vzKmS = (mvt * uz + rvdot * vz) * VKMPERSEC

        if (!rxKm.isFinite() || !ryKm.isFinite() || !rzKm.isFinite()) return null
        return TemeState(rxKm, ryKm, rzKm, vxKmS, vyKmS, vzKmS)
    }

    /**
     * Converts TEME position/velocity at [jdUtc] to WGS-84 geodetic coordinates.
     */
    fun temeToGeodetic(state: TemeState, jdUtc: Double): SatellitePosition? {
        val gmst = gstime(jdUtc)
        val cosG = cos(gmst)
        val sinG = sin(gmst)
        // Rotate TEME -> ECEF around Z by +GMST.
        val x = cosG * state.rxKm + sinG * state.ryKm
        val y = -sinG * state.rxKm + cosG * state.ryKm
        val z = state.rzKm

        val lonRad = atan2(y, x)
        val rxy = sqrt(x * x + y * y)
        var latRad = atan2(z, rxy)
        var altKm = 0.0

        for (i in 0 until 6) {
            val sinLat = sin(latRad)
            val c = 1.0 / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
            val n = WGS84_A_KM * c
            val prevLat = latRad
            latRad = atan2(z + n * WGS84_E2 * sinLat, rxy)
            val cosLat = cos(latRad)
            altKm = if (abs(cosLat) > 1.0e-6) {
                rxy / cosLat - n
            } else {
                abs(z) / abs(sinLat) - n * (1.0 - WGS84_E2)
            }
            if (abs(latRad - prevLat) < 1.0e-10) break
        }

        val latDeg = latRad * RAD2DEG
        val lonDeg = lonRad * RAD2DEG
        val speed = sqrt(
            state.vxKmPerSec * state.vxKmPerSec +
                state.vyKmPerSec * state.vyKmPerSec +
                state.vzKmPerSec * state.vzKmPerSec
        )

        if (!latDeg.isFinite() || !lonDeg.isFinite() || !altKm.isFinite() || altKm < 80.0) {
            return null
        }
        return SatellitePosition(
            latDeg = latDeg.coerceIn(-90.0, 90.0),
            lonDeg = ((lonDeg + 540.0) % 360.0) - 180.0,
            altitudeKm = altKm,
            speedKmPerSec = if (speed.isFinite()) speed else 0.0
        )
    }

    /**
     * Greenwich Mean Sidereal Time (rad) per Vallado AIAA 2006-6753 `gstime`.
     */
    fun gstime(jdUt1: Double): Double {
        val tut1 = (jdUt1 - 2451545.0) / 36525.0
        var temp = -6.2e-6 * tut1 * tut1 * tut1 +
            0.093104 * tut1 * tut1 +
            (876600.0 * 3600.0 + 8640184.812866) * tut1 +
            67310.54841
        temp = (temp * DEG2RAD / 240.0) % TWO_PI
        if (temp < 0.0) temp += TWO_PI
        return temp
    }

    /**
     * Parses a CelesTrak ISO-8601 UTC epoch string into Julian Date (works on Android API 24+).
     */
    fun parseIsoEpochToJdUtc(epochIso: String): Double? {
        val m = ISO_EPOCH_REGEX.matchEntire(epochIso.trim()) ?: return null
        var year = m.groupValues[1].toIntOrNull() ?: return null
        var month = m.groupValues[2].toIntOrNull() ?: return null
        val day = m.groupValues[3].toIntOrNull() ?: return null
        val hour = m.groupValues[4].toIntOrNull() ?: return null
        val minute = m.groupValues[5].toIntOrNull() ?: return null
        val second = m.groupValues[6].toDoubleOrNull() ?: return null

        if (month <= 2) {
            year -= 1
            month += 12
        }
        val a = floor(year / 100.0)
        val b = 2.0 - a + floor(a / 4.0)
        val jdDay = floor(365.25 * (year + 4716)) + floor(30.6001 * (month + 1)) + day + b - 1524.5
        return jdDay + (hour + minute / 60.0 + second / 3600.0) / 24.0
    }

    fun unixMillisToJdUtc(utcTimeMillis: Long): Double =
        utcTimeMillis / 86_400_000.0 + 2440587.5

    private fun normalizeTwoPi(x: Double): Double {
        var r = x % TWO_PI
        if (r < 0.0) r += TWO_PI
        return r
    }
}
