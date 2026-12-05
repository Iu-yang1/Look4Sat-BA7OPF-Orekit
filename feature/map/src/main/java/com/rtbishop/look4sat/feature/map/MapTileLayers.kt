/*
 * Look4Sat. Copyright (C) 2019-2026 Arty Bishop and contributors.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.rtbishop.look4sat.feature.map

import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import com.rtbishop.look4sat.core.domain.model.MapSource
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.FolderOverlay
import org.osmdroid.views.overlay.TilesOverlay
import java.net.URLEncoder

// region Tile sources
internal var configuredTileMapView: MapView? = null
internal var configuredTileSource: String? = null
internal var configuredTileIsLightUi: Boolean? = null

internal fun configureTileSources(mapView: MapView, mapSource: String, tiandituKey: String, isLightUi: Boolean) {
    val key = tiandituKey.trim()
    val layers = tiandituLayers(mapSource)
    val offlineSource = layers == null || key.isBlank()
    offlineTilesActive = offlineSource
    val sourceKey = if (offlineSource) MapSource.OSM else "${layers.base}:$key"
    if (configuredTileMapView === mapView && configuredTileSource == sourceKey &&
        configuredTileIsLightUi == isLightUi
    ) return

    configuredTileMapView = mapView
    configuredTileSource = sourceKey
    configuredTileIsLightUi = isLightUi
    (mapView.overlays.getOrNull(OVERLAY_TDT_LABELS) as? TilesOverlay)?.onDetach(mapView)

    if (offlineSource) {
        mapView.setUseDataConnection(false)
        mapView.setTileSource(offlineTileSource)
        mapView.maxZoomLevel = OFFLINE_MAX_ZOOM
        // The dark-map filter belongs to the dark theme only; the light theme shows plain tiles.
        mapView.overlayManager.tilesOverlay.applyTileOverlayDefaults(if (isLightUi) null else darkTileFilter)
        mapView.overlays[OVERLAY_TDT_LABELS] = FolderOverlay()
        requestTileRefresh(mapView)
        return
    }

    mapView.setUseDataConnection(true)
    mapView.setTileSource(TiandituTileSource(layer = layers.base, key = key))
    mapView.maxZoomLevel = TIANDITU_MAX_ZOOM
    mapView.overlayManager.tilesOverlay.applyTileOverlayDefaults(null)
    mapView.overlays[OVERLAY_TDT_LABELS] = TilesOverlay(
        MapTileProviderBasic(mapView.context, TiandituTileSource(layer = layers.label, key = key)),
        mapView.context
    ).apply {
        applyTileOverlayDefaults(null)
        setUseDataConnection(true)
    }
    requestTileRefresh(mapView)
}

internal data class TiandituLayers(val base: String, val label: String)

internal fun tiandituLayers(mapSource: String): TiandituLayers? = when (MapSource.normalize(mapSource)) {
    MapSource.TIANDITU_VECTOR -> TiandituLayers(base = "vec", label = "cva")
    MapSource.TIANDITU_IMAGE -> TiandituLayers(base = "img", label = "cia")
    else -> null
}

internal fun TilesOverlay.applyTileOverlayDefaults(colorFilter: ColorMatrixColorFilter?) {
    setColorFilter(colorFilter)
    setLoadingBackgroundColor(Color.TRANSPARENT)
    setLoadingLineColor(Color.TRANSPARENT)
}

internal fun requestTileRefresh(mapView: MapView) {
    mapView.post {
        mapView.requestLayout()
        mapView.invalidate()
    }
}

internal fun buildTiandituWmtsUrl(
    baseUrl: String,
    layer: String,
    zoom: Int,
    row: Int,
    col: Int,
    encodedKey: String
): String = "$baseUrl?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=$layer" +
    "&STYLE=default&TILEMATRIXSET=w&FORMAT=tiles&TILEMATRIX=$zoom&TILEROW=$row&TILECOL=$col&tk=$encodedKey"

internal class TiandituTileSource(
    internal val layer: String,
    key: String
) : OnlineTileSourceBase(
    "tianditu-wmts-https-$layer",
    1,
    TIANDITU_MAX_ZOOM.toInt(),
    256,
    ".png",
    Array(8) { index -> "https://t$index.tianditu.gov.cn/${layer}_w/wmts" },
    "Tianditu"
) {
    internal val encodedKey = URLEncoder.encode(key, Charsets.UTF_8.name())

    override fun getTileURLString(pMapTileIndex: Long): String = buildTiandituWmtsUrl(
        baseUrl = getBaseUrl(),
        layer = layer,
        zoom = MapTileIndex.getZoom(pMapTileIndex),
        row = MapTileIndex.getY(pMapTileIndex),
        col = MapTileIndex.getX(pMapTileIndex),
        encodedKey = encodedKey
    )
}
// endregion
