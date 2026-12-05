/*
 * Look4Sat. Copyright (C) 2019-2026 Arty Bishop and contributors.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.rtbishop.look4sat.feature.map

import android.graphics.Paint
import com.rtbishop.look4sat.core.domain.predict.OrbitalPos
import com.rtbishop.look4sat.core.domain.utility.clipLon
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.FolderOverlay
import org.osmdroid.views.overlay.Polyline
import kotlin.math.abs

/** Reuses footprint arcs and world copies; never owns a propagation session. */
internal class SatelliteFootprintLayer(
    private val overlayIndex: Int,
    private val paint: Paint,
    private val worldTurns: (List<GeoPoint>) -> IntArray
) {
    /** Footprint circle, split into arcs that each stay on one side of the date line */
    private var footprintOverlay: FolderOverlay? = null
    private val footprintArcs = ArrayList<MutableList<GeoPoint>>(4)
    private val footprintLines = ArrayList<Polyline>(4)

    fun update(orbitalPos: OrbitalPos, mapView: MapView) {
        try {
            val rangeCircle = orbitalPos.getRangeCircle()
            // One polyline per arc, but the overlay itself is reused: replacing it detaches objects
            // osmdroid is still drawing (same reason as the marker folder).
            val overlay = footprintOverlay?.takeIf { mapView.overlays.getOrNull(overlayIndex) === it }
                ?: FolderOverlay().also {
                    footprintOverlay = it
                    mapView.overlays[overlayIndex] = it
                }
            overlay.items.clear()
            // The circle's longitudes are unwrapped around the subpoint, so they run past ±180 and a
            // single polyline would step across the date line — osmdroid draws that step as a line
            // straight over to the other side of the map (the circle looks broken and wrapped). Clip
            // each point and start a new arc wherever the clipped value jumps the meridian.
            var arcCount = 0
            var arc: MutableList<GeoPoint>? = null
            var previousLon = 0.0
            var hasPrevious = false
            for (point in rangeCircle) {
                val lon = clipLon(point.longitude)
                if (arc == null || (hasPrevious && abs(lon - previousLon) > 180.0)) {
                    arc = footprintArcs.getOrNull(arcCount)
                        ?: ArrayList<GeoPoint>(rangeCircle.size).also { footprintArcs.add(it) }
                    arc.clear()
                    arcCount++
                }
                arc.add(GeoPoint(point.latitude, lon))
                previousLon = lon
                hasPrevious = true
            }
            var lineIndex = 0
            for (index in 0 until arcCount) {
                val arc = footprintArcs[index]
                // Same world-copy reasoning as the track: near the meridian the arc that continues on
                // the other side is drawn outside the visible copy unless it also exists one world over.
                for (turn in worldTurns(arc)) {
                    while (footprintLines.size <= lineIndex) {
                        footprintLines.add(Polyline().apply { outlinePaint.set(paint) })
                    }
                    val line = footprintLines[lineIndex]
                    lineIndex++
                    line.setPoints(
                        if (turn == 0) arc
                        else arc.map { GeoPoint(it.latitude, it.longitude + turn * 360.0) }
                    )
                    overlay.add(line)
                }
            }
        } catch (e: Exception) {
            println(e)
        }
    }

    fun clear() {
        footprintOverlay = null
        footprintArcs.clear()
        footprintLines.clear()
    }
}
