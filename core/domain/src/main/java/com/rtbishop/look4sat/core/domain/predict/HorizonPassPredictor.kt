/*
 * Look4Sat. Amateur radio satellite tracker and pass predictor.
 * Copyright (C) 2019-2026 Arty Bishop and contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.rtbishop.look4sat.core.domain.predict

import kotlin.math.roundToLong

/**
 * Apparent geometric visibility (no refraction or terrain). If a rise or set cannot be
 * bracketed within one additional orbit, its endpoint is a search bound, not an event.
 */
data class HorizonWindow(
    val start: Long,
    val end: Long,
    val hasRise: Boolean,
    val hasSet: Boolean
)

data class ElevationPeak(val time: Long, val radians: Double)

data class HorizonIntersection(
    val common: HorizonWindow,
    val stationA: HorizonWindow,
    val stationB: HorizonWindow
)

/** Intersect geometric windows without sampling their (potentially very short) overlap. */
fun intersectHorizonWindows(
    stationA: List<HorizonWindow>,
    stationB: List<HorizonWindow>,
    start: Long,
    end: Long
): List<HorizonWindow> = intersectStationHorizons(stationA, stationB, start, end).map { it.common }

/** Keep each observer's original AOS/LOS instead of inferring it from the shared interval. */
fun intersectStationHorizons(
    stationA: List<HorizonWindow>,
    stationB: List<HorizonWindow>,
    start: Long,
    end: Long
): List<HorizonIntersection> = buildList {
    var i = 0
    var j = 0
    while (i < stationA.size && j < stationB.size) {
        val a = stationA[i]
        val b = stationB[j]
        val lo = maxOf(a.start, b.start)
        val hi = minOf(a.end, b.end)
        if (hi > lo && lo < end && hi > start) {
            val rise = (a.start == lo && a.hasRise) || (b.start == lo && b.hasRise)
            val set = (a.end == hi && a.hasSet) || (b.end == hi && b.hasSet)
            val common = HorizonWindow(if (rise) lo else maxOf(lo, start), if (set) hi else minOf(hi, end), rise, set)
            if (common.end > common.start) add(HorizonIntersection(common, a, b))
        }
        if (a.end <= b.end) i++
        if (b.end <= a.end) j++
    }
}
