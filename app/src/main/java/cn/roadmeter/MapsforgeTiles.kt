package cn.roadmeter

import android.content.Context
import org.mapsforge.core.graphics.TileBitmap
import org.mapsforge.core.model.Rotation
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.Parameters
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.labels.TileBasedLabelStore
import org.mapsforge.map.layer.renderer.DatabaseRenderer
import org.mapsforge.map.layer.renderer.RendererJob
import org.mapsforge.map.model.DisplayModel
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.StreamRenderTheme
import org.mapsforge.map.rendertheme.rule.RenderThemeFuture
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

internal fun MapReadResult?.hasTileData() =
    this != null && (isWater || ways.isNotEmpty() || pois.isNotEmpty())

/** Hand the checked data to the renderer without re-reading the same map blocks from disk. */
private class RenderingMapFile(file: File) : MapFile(file, "zh") {
    private var prepared: Pair<Tile, MapReadResult>? = null

    fun renderIfPresent(tile: Tile, render: (MapReadResult) -> TileBitmap?): TileBitmap? {
        val data = super.readMapData(tile) ?: return null
        if (!data.hasTileData()) return null
        prepared = tile to data
        return try { render(data) } finally { prepared = null }
    }

    override fun readMapData(tile: Tile): MapReadResult? =
        prepared?.takeIf { it.first == tile }?.second ?: super.readMapData(tile)
}

internal class MapsforgeTiles private constructor(private val map: RenderingMapFile, factory: AndroidGraphicFactory,
    renderTheme: StreamRenderTheme, private val pixels:Int, poiFile: File, private val rideNames: Boolean) : OfflineTileReader {
    // The geographic tile is always 256 CSS pixels. Scale the theme and its bitmap together.
    private val model = DisplayModel().apply {
        setFixedTileSize(pixels)
        userScaleFactor = (pixels / 256f) / DisplayModel.getDeviceScaleFactor()
    }
    private val theme = RenderThemeFuture(factory, renderTheme, model).apply { run(); get() }
    private val cache = InMemoryTileCache((24 * 256 * 256 / (pixels * pixels)).coerceAtLeast(2))
    private val labels = LandmarkTileCache<Tile>(cache.capacity)
    // DatabaseRenderer records its label candidates here after drawing. Consume
    // them immediately, retaining only the rectangles, never bitmaps or paints.
    private val captions = TileBasedLabelStore(1)
    private val renderer = DatabaseRenderer(map, factory, cache, captions, true, false, null)
    private val poi = MapsforgePoi.open(poiFile)

    override fun tile(z: Int, x: Int, y: Int): OfflineMapTile? {
        val tile = Tile(x, y, z.toByte(), pixels)
        if (!map.supportsTile(tile)) return null
        val job = RendererJob(tile, map, theme, model, 1f, false, false)
        val image = cache.get(job) ?: map.renderIfPresent(tile) { data ->
            val features = landmarkTile(data, tile, poi?.points(tile).orEmpty(), rideNames)
            renderer.executeJob(job)?.also {
                val text = captions.remove(tile).orEmpty()
                val boxes = if (z < 14) emptyList() else text.mapNotNull { label ->
                    label.getClashRect(Rotation.NULL_ROTATION)?.let(tile::labelBox)
                }
                labels[tile] = features.copy(boxes = boxes)
            }
        } ?: return null
        return try {
            val out = ByteArrayOutputStream()
            image.compress(out)
            OfflineMapTile("image/png", out.toByteArray(), labels[tile])
        } finally {
            image.decrementRefCount()
        }
    }

    override fun close() {
        poi?.close()
        captions.destroy()
        cache.destroy()
        theme.decrementRefCount()
        map.close()
    }

    companion object {
        private var initialized = false
        @Synchronized fun open(context: Context, file: File, dark: Boolean, pixels:Int, rideNames: Boolean): MapsforgeTiles {
            if (!initialized) {
                // RGB565 shifts the pale day colours and merges adjacent night shades.
                Parameters.ANDROID_32BIT_COLOR = true
                AndroidGraphicFactory.createInstance(context.applicationContext)
                initialized = true
            }
            val map = RenderingMapFile(file)
            try { return MapsforgeTiles(map, AndroidGraphicFactory.INSTANCE, tafengMapTheme(context.assets, dark, rideNames),
                pixels, File(file.parentFile, MapsforgePoi.FILE_NAME), rideNames) }
            catch (e: Exception) { map.close(); throw IOException("离线地图绘制失败", e) }
        }

        fun inspect(file: File, id: String, name: String): OfflineMapPack {
            val map = try { MapFile(file, "zh") } catch (e: RuntimeException) {
                throw IOException("无法读取 Mapsforge 地图，请确认文件已下载完整。", e)
            }
            try {
                val info = map.mapFileInfo
                val b = info.boundingBox
                return OfflineMapPack(id, provinceName(name) ?: name, "© OpenStreetMap contributors",
                    info.zoomLevelMin.toInt(), info.zoomLevelMax.toInt(), b.minLongitude, b.minLatitude,
                    b.maxLongitude, b.maxLatitude, file.length(), true, mapsforge = true)
            } finally { map.close() }
        }
    }
}
