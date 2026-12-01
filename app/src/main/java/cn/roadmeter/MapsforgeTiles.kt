package cn.roadmeter

import android.content.Context
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.Parameters
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.renderer.DatabaseRenderer
import org.mapsforge.map.layer.renderer.RendererJob
import org.mapsforge.map.model.DisplayModel
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.StreamRenderTheme
import org.mapsforge.map.rendertheme.rule.RenderThemeFuture
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

internal class MapsforgeTiles private constructor(private val map: MapFile, factory: AndroidGraphicFactory,
    renderTheme: StreamRenderTheme) : OfflineTileReader {
    // Leaflet works in CSS pixels and handles the device density in the WebView.
    private val model = DisplayModel().apply {
        setFixedTileSize(256)
        userScaleFactor = 1f / DisplayModel.getDeviceScaleFactor()
    }
    private val theme = RenderThemeFuture(factory, renderTheme, model).apply { run(); get() }
    private val cache = InMemoryTileCache(24)
    private val renderer = DatabaseRenderer(map, factory, cache, null, true, false, null)

    override fun tile(z: Int, x: Int, y: Int): OfflineMapTile? {
        val tile = Tile(x, y, z.toByte(), 256)
        if (!map.supportsTile(tile)) return null
        val job = RendererJob(tile, map, theme, model, 1f, false, false)
        val image = cache.get(job) ?: renderer.executeJob(job) ?: return null
        return try {
            val out = ByteArrayOutputStream()
            image.compress(out)
            OfflineMapTile("image/png", out.toByteArray())
        } finally {
            image.decrementRefCount()
        }
    }

    override fun close() {
        cache.destroy()
        theme.decrementRefCount()
        map.close()
    }

    companion object {
        private var initialized = false
        @Synchronized fun open(context: Context, file: File, dark: Boolean): MapsforgeTiles {
            if (!initialized) {
                // RGB565 shifts the pale day colours and merges adjacent night shades.
                Parameters.ANDROID_32BIT_COLOR = true
                AndroidGraphicFactory.createInstance(context.applicationContext)
                initialized = true
            }
            val map = MapFile(file, "zh")
            try { return MapsforgeTiles(map, AndroidGraphicFactory.INSTANCE, tafengMapTheme(context.assets, dark)) }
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
