package cn.roadmeter

import org.mapsforge.core.model.BoundingBox
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile
import java.io.File

/** Enumerate just the physical blocks crossed by the corridor, never the whole route bounding box. */
internal fun supplyBlocks(areas: List<BoundingBox>, base: Byte, limit: Int): Set<Tile> {
    require(base in 12..20)
    val blocks = linkedSetOf<Tile>()
    for (box in areas) {
        val left = MercatorProjection.longitudeToTileX(box.minLongitude, base)
        val right = MercatorProjection.longitudeToTileX(box.maxLongitude, base)
        val top = MercatorProjection.latitudeToTileY(box.maxLatitude, base)
        val bottom = MercatorProjection.latitudeToTileY(box.minLatitude, base)
        for (x in left..right) for (y in top..bottom) {
            blocks.add(Tile(x, y, base, 256))
            require(blocks.size <= limit)
        }
    }
    return blocks
}

/** One short-lived, POI-only reader per unindexed region. Budgets cover all packs in a search. */
internal class MapSupplyReader(private val checkActive: () -> Unit) {
    private var remainingBlocks = 64
    private var inspected = 0

    fun scan(file: File, areas: List<BoundingBox>, corridor: SupplyCorridor): Long? {
        checkActive()
        val map = MapFile(file, "zh")
        try {
            val zoom = minOf(17, map.mapFileInfo.zoomLevelMax.toInt()).toByte()
            val base = requireNotNull(map.mapFileHeader.getSubFileParameter(zoom.toInt())).baseZoomLevel
            require(base <= zoom)
            val span = 1 shl (zoom - base)
            for (block in supplyBlocks(areas, base, remainingBlocks)) {
                checkActive()
                if (!map.supportsTile(block)) continue
                remainingBlocks--
                // A single block contains many detail tiles. Query their union once so small
                // facilities are included without decoding the same physical block repeatedly.
                val x = block.tileX * span
                val y = block.tileY * span
                val first = Tile(x, y, zoom, 256)
                val last = Tile(x + span - 1, y + span - 1, zoom, 256)
                val data = requireNotNull(map.readPoiData(first, last))
                for (poi in data.pois) {
                    if (inspected % 64 == 0) checkActive()
                    require(++inspected <= 65_536)
                    if (areas.any { it.contains(poi.position) }) corridor.accept(poi)
                }
            }
            return map.mapFileInfo.mapDate.takeIf { it > 0 }
        } finally {
            map.close()
        }
    }
}
