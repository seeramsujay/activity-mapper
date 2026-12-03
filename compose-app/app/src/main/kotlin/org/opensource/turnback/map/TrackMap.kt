package org.opensource.turnback.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.pow

/** Map viewport: centre and fractional zoom. [follow] keeps the camera on the latest point. */
@Stable
class MapCamera(centerLat: Double, centerLng: Double, zoom: Double) {
    var centerLat by mutableDoubleStateOf(centerLat)
    var centerLng by mutableDoubleStateOf(centerLng)
    var zoom by mutableDoubleStateOf(zoom)
    var follow by mutableStateOf(true)

    fun moveTo(lat: Double, lng: Double) {
        centerLat = lat
        centerLng = lng
    }

    /** Fits a set of points into a viewport of [size] pixels. */
    fun fit(points: List<Pair<Double, Double>>, size: IntSize, maxZoom: Int) {
        if (points.isEmpty() || size.width == 0 || size.height == 0) return
        val south = points.minOf { it.first }
        val north = points.maxOf { it.first }
        val west = points.minOf { it.second }
        val east = points.maxOf { it.second }
        centerLat = (south + north) / 2
        centerLng = (west + east) / 2
        var z = maxZoom.toDouble()
        while (z > 2) {
            val w = TileMath.lngToX(east, z) - TileMath.lngToX(west, z)
            val h = TileMath.latToY(south, z) - TileMath.latToY(north, z)
            if (w < size.width * 0.8 && h < size.height * 0.8) break
            z -= 0.25
        }
        zoom = z
    }
}

@Composable
fun rememberMapCamera(lat: Double = 20.0, lng: Double = 0.0, zoom: Double = 2.0) = remember { MapCamera(lat, lng, zoom) }

/**
 * Raster map with the recorded trail on top.
 *
 * - [track] is drawn as one line; points after [turnIndex] (the return leg) use [returnColor].
 * - A marker shows the start, and a dot the latest position.
 * - Pinch to zoom, drag to pan; any gesture turns [MapCamera.follow] off.
 */
@Composable
fun TrackMap(
    tiles: TileCache,
    source: TileSource,
    camera: MapCamera,
    track: List<Pair<Double, Double>>,
    modifier: Modifier = Modifier,
    turnIndex: Int? = null,
    allowNetwork: Boolean = true,
    trailColor: Color = MaterialTheme.colorScheme.primary,
    returnColor: Color = MaterialTheme.colorScheme.error,
    highlight: IntRange? = null,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Live tracks only grow, so size + endpoints identify a track without an O(n) equals.
    val projected = remember(track.size, track.firstOrNull(), track.lastOrNull()) { ProjectedTrack(track) }
    val loaded = remember(source) { mutableStateMapOf<TileKey, ImageBitmap>() }

    val z = floor(camera.zoom).toInt().coerceIn(1, source.maxZoom)
    val scale = 2.0.pow(camera.zoom - z)
    val centerX = TileMath.lngToX(camera.centerLng, z.toDouble())
    val centerY = TileMath.latToY(camera.centerLat, z.toDouble())
    val visible = visibleTiles(centerX, centerY, scale, size, z)

    LaunchedEffect(visible, source, allowNetwork) {
        // Hold only what is on screen; TileCache's bounded LRU keeps recently seen tiles.
        val keep = visible.toSet()
        loaded.keys.filter { it !in keep }.forEach { loaded.remove(it) }
        // Memory hits first, then disk/network in parallel (TileCache caps network concurrency).
        val missing = visible.filter { key ->
            key !in loaded && tiles.memoryTile(source, key)?.also { loaded[key] = it } == null
        }
        coroutineScope {
            missing.forEach { key -> launch { tiles.load(source, key, allowNetwork)?.let { loaded[key] = it } } }
        }
    }

    // Tiles extend past the edges; clip so they never draw over neighbouring content.
    Box(modifier.clipToBounds().onSizeChanged { size = it }) {
        Canvas(
            Modifier
                .matchParentSize()
                .background(Color(0xFF1B1B1B))
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoomChange, _ ->
                        camera.follow = false
                        val zNow = camera.zoom
                        val newZoom = (zNow + kotlin.math.log2(zoomChange.toDouble())).coerceIn(2.0, source.maxZoom.toDouble())
                        // Keep the point under the fingers fixed while zooming, then apply the pan.
                        val cx = TileMath.lngToX(camera.centerLng, zNow)
                        val cy = TileMath.latToY(camera.centerLat, zNow)
                        val fx = cx + (centroid.x - size.width / 2.0)
                        val fy = cy + (centroid.y - size.height / 2.0)
                        val k = 2.0.pow(newZoom - zNow)
                        val nx = fx * k - (centroid.x - size.width / 2.0) - pan.x
                        val ny = fy * k - (centroid.y - size.height / 2.0) - pan.y
                        camera.zoom = newZoom
                        camera.centerLng = TileMath.xToLng(nx, newZoom)
                        camera.centerLat = TileMath.yToLat(ny, newZoom)
                    }
                },
        ) {
            val tilePx = (TileMath.TILE_SIZE * scale).toFloat()
            for (key in visible) {
                val image = loaded[key] ?: continue
                val left = ((key.x * TileMath.TILE_SIZE - centerX) * scale + this.size.width / 2).toFloat()
                val top = ((key.y * TileMath.TILE_SIZE - centerY) * scale + this.size.height / 2).toFloat()
                drawImage(
                    image = image,
                    dstOffset = IntOffset(left.toInt(), top.toInt()),
                    dstSize = IntSize(tilePx.toInt() + 1, tilePx.toInt() + 1),
                )
            }
            drawTrack(projected, turnIndex, highlight, camera.zoom, camera.centerLat, camera.centerLng, trailColor, returnColor)
        }
        Text(
            text = source.attribution,
            fontSize = 9.sp,
            color = Color.White.copy(alpha = 0.8f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

private fun visibleTiles(centerX: Double, centerY: Double, scale: Double, size: IntSize, z: Int): List<TileKey> {
    if (size.width == 0 || size.height == 0) return emptyList()
    val halfW = size.width / 2.0 / scale
    val halfH = size.height / 2.0 / scale
    val n = 1 shl z
    val x0 = floor((centerX - halfW) / TileMath.TILE_SIZE).toInt()
    val x1 = floor((centerX + halfW) / TileMath.TILE_SIZE).toInt()
    val y0 = floor((centerY - halfH) / TileMath.TILE_SIZE).toInt().coerceAtLeast(0)
    val y1 = floor((centerY + halfH) / TileMath.TILE_SIZE).toInt().coerceAtMost(n - 1)
    return buildList {
        for (y in y0..y1) for (x in x0..x1) add(TileKey(z, ((x % n) + n) % n, y))
    }.distinct() // at low zoom the view can wrap onto the same tile twice
}

/**
 * Track coordinates projected once to zoom-0 Web Mercator pixels; drawing only scales them,
 * so a pan or pinch does no trigonometry per point.
 */
private class ProjectedTrack(track: List<Pair<Double, Double>>) {
    val x = DoubleArray(track.size) { TileMath.lngToX(track[it].second, 0.0) }
    val y = DoubleArray(track.size) { TileMath.latToY(track[it].first, 0.0) }
    val size get() = x.size
}

private fun DrawScope.drawTrack(
    track: ProjectedTrack,
    turnIndex: Int?,
    highlight: IntRange?,
    zoom: Double,
    centerLat: Double,
    centerLng: Double,
    trailColor: Color,
    returnColor: Color,
) {
    if (track.size == 0) return
    val k = 2.0.pow(zoom)
    val cx = TileMath.lngToX(centerLng, zoom)
    val cy = TileMath.latToY(centerLat, zoom)
    fun screen(i: Int) = Offset(
        (track.x[i] * k - cx + size.width / 2).toFloat(),
        (track.y[i] * k - cy + size.height / 2).toFloat(),
    )
    val lastIndex = track.size - 1

    // Skip points closer than ~1.5 px to the previous drawn one: long tracks stay cheap to draw.
    fun pathOf(range: IntRange): Path {
        val path = Path()
        var last: Offset? = null
        for (i in range) {
            val o = screen(i)
            if (last == null) path.moveTo(o.x, o.y)
            else if ((o - last).getDistanceSquared() < 2.25f && i != range.last) continue
            else path.lineTo(o.x, o.y)
            last = o
        }
        return path
    }

    val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val split = turnIndex?.coerceIn(0, lastIndex)
    val all = 0..lastIndex
    if (highlight != null) {
        drawPath(pathOf(all), trailColor.copy(alpha = 0.3f), style = stroke)
        if (!highlight.isEmpty()) drawPath(pathOf(highlight.first.coerceAtLeast(0)..highlight.last.coerceAtMost(lastIndex)), trailColor, style = stroke)
    } else if (split == null) {
        drawPath(pathOf(all), trailColor, style = stroke)
    } else {
        drawPath(pathOf(0..split), trailColor, style = stroke)
        if (split < lastIndex) drawPath(pathOf(split..lastIndex), returnColor, style = stroke)
    }

    val start = screen(0)
    drawCircle(Color.White, radius = 7.dp.toPx(), center = start)
    drawCircle(Color(0xFF10B981), radius = 5.dp.toPx(), center = start)
    val now = screen(lastIndex)
    drawCircle(Color.White, radius = 8.dp.toPx(), center = now)
    drawCircle(Color(0xFF2563EB), radius = 6.dp.toPx(), center = now)
}
