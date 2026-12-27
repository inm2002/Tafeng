package cn.roadmeter

import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.text.Html
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

internal fun offlineTileRow(z: Int, x: Int, y: Int, xyz: Boolean): Int? {
    if (z !in 0..30) return null
    val count = 1 shl z
    if (x !in 0 until count || y !in 0 until count) return null
    return if (xyz) y else count - y - 1
}

internal fun rasterMime(data: ByteArray): String? {
    fun at(offset: Int, vararg pattern: Int) = data.size >= offset + pattern.size &&
        pattern.indices.all { (data[offset + it].toInt() and 255) == pattern[it] }
    return when {
        at(0, 137,80,78,71,13,10,26,10) -> "image/png"
        at(0, 255,216,255) -> "image/jpeg"
        at(0, 82,73,70,70) && at(8, 87,69,66,80) -> "image/webp"
        else -> null
    }
}

private fun readableRasterMime(bytes: ByteArray): String? {
    val mime = rasterMime(bytes) ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return mime.takeIf { bounds.outWidth > 0 && bounds.outHeight > 0 }
}

/** Ignore malformed bounds as a whole. Omitting a bad coordinate would shift every value after it. */
internal fun mbtilesBounds(raw: String): List<Double>? {
    val fields = raw.split(',', limit = 5)
    if (fields.size != 4) return null
    val bounds = fields.map { it.trim().toDoubleOrNull() ?: return null }
    val (west, south, east, north) = bounds
    if (west !in -180.0..180.0 || east !in -180.0..180.0 || west == east ||
        south !in -90.0..90.0 || north !in -90.0..90.0 || south >= north) return null
    return bounds
}

/** Inspection, coverage probes and tile reads share one read-only MBTiles policy.
 * Each operation owns its connection, so a long coverage scan never blocks the renderer. */
internal object MbtilesArchive {
    private const val tileLimit = 6 * 1024 * 1024
    private const val tileWhere = " FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=? LIMIT 1"

    fun reader(file: File, xyz: Boolean): OfflineTileReader = object : OfflineTileReader {
        private val db = file.openMapDatabase()
        override fun tile(z: Int, x: Int, y: Int): OfflineMapTile? {
            val row = offlineTileRow(z, x, y, xyz) ?: return null
            val bytes = tileBytes(db, z, x, row) ?: return null
            val mime = readableRasterMime(bytes) ?: return null
            return OfflineMapTile(mime, bytes)
        }
        override fun close() = db.close()
    }

    private fun tileBytes(db: SQLiteDatabase, z: Int, x: Int, row: Int): ByteArray? {
        val args = arrayOf(z.toString(), x.toString(), row.toString())
        val size = db.rawQuery("SELECT length(tile_data)$tileWhere", args).use {
            if (it.moveToFirst()) it.getLong(0) else return null
        }
        if (size !in 1L..tileLimit.toLong()) return null
        // Old Android CursorWindow implementations cannot hold multi-megabyte images in one row.
        if (size <= 512 * 1024) return db.rawQuery("SELECT tile_data$tileWhere", args).use {
            if (it.moveToFirst()) it.getBlob(0) else null
        }
        val bytes = ByteArray(size.toInt())
        var offset = 0
        while (offset < bytes.size) {
            val chunk = db.rawQuery("SELECT substr(tile_data,?,524288)$tileWhere",
                arrayOf((offset + 1).toString(), *args)).use { if (it.moveToFirst()) it.getBlob(0) else return null }
            if (chunk.isEmpty() || chunk.size > bytes.size - offset) return null
            chunk.copyInto(bytes, offset)
            offset += chunk.size
        }
        return bytes
    }

    fun <T> withCoverageReader(file: File, xyz: Boolean, block: ((Int, Int, Int) -> Boolean) -> T): T =
        file.openMapDatabase().use { db ->
            block { z, x, y ->
                val row = offlineTileRow(z, x, y, xyz)
                row != null && hasRasterTile(db, z, x, row)
            }
        }

    private fun hasRasterTile(db: SQLiteDatabase, z: Int, x: Int, row: Int): Boolean {
        // Route coverage can probe many tiles. Most image dimensions fit in the first few KiB.
        val headerSize=8192
        val args=arrayOf(z.toString(),x.toString(),row.toString())
        val query="SELECT length(tile_data),substr(tile_data,1,$headerSize)$tileWhere"
        db.rawQuery(query,args).use { cursor ->
            if(!cursor.moveToFirst() || cursor.getLong(0) !in 1L..tileLimit.toLong()) return false
            val header=cursor.getBlob(1)
            if(readableRasterMime(header)!=null) return true
            if(cursor.getLong(0)<=headerSize || rasterMime(header)==null) return false
        }
        // JPEG or WebP can carry large metadata sections ahead of the image dimensions.
        return tileBytes(db,z,x,row)?.let(::readableRasterMime)!=null
    }

    fun inspect(file: File, id: String, fallbackName: String): OfflineMapPack = file.openMapDatabase().use { db ->
        val metadata = mutableMapOf<String,String>()
        db.rawQuery("SELECT name,substr(value,1,4096) FROM metadata WHERE name IN ('name','format','bounds','scheme','attribution') LIMIT 32", null).use {
            while (it.moveToNext()) if (!it.isNull(1)) metadata[it.getString(0)] = it.getString(1).trim()
        }
        val format = metadata["format"]?.lowercase(Locale.ROOT)
        if (format !in setOf(null, "", "png","jpg","jpeg","webp","mixed","image/png","image/jpeg","image/webp")) {
            throw IOException("此包使用 ${format?.take(16)} 格式，请选择 PNG、JPEG 或 WebP 栅格 MBTiles。")
        }
        val xyz = when (metadata["scheme"]?.lowercase(Locale.ROOT)) {
            null, "", "tms" -> false
            "xyz" -> true
            else -> throw IOException("此包的瓦片坐标方案无法识别，需要 TMS 或 XYZ。")
        }
        val (minZoom, maxZoom) = db.rawQuery("SELECT min(zoom_level),max(zoom_level) FROM tiles", null).use {
            if (!it.moveToFirst() || it.isNull(0)) throw IOException("此地图包没有瓦片。")
            it.getInt(0) to it.getInt(1)
        }
        if (minZoom !in 0..30 || maxZoom !in minZoom..30) throw IOException("地图缩放级别无效。")
        val sample = db.rawQuery("SELECT zoom_level,tile_column,tile_row FROM tiles LIMIT 1", null).use {
            if (!it.moveToFirst()) throw IOException("此地图包没有瓦片。")
            Triple(it.getInt(0), it.getInt(1), it.getInt(2))
        }
        if (offlineTileRow(sample.first, sample.second, sample.third, xyz) == null) throw IOException("地图行列编号无效。")
        val probe = tileBytes(db, sample.first,sample.second,sample.third)
            ?: throw IOException("地图瓦片为空或超出单片读取上限。")
        if (readableRasterMime(probe) == null)
            throw IOException("瓦片不是可读取的 PNG、JPEG 或 WebP 图片。")

        val bounds = metadata["bounds"]?.let(::mbtilesBounds) ?: inferBounds(db, maxZoom, xyz)
        // Retain the credit as text. Imported HTML must never become executable map content.
        val credit = Html.fromHtml(metadata["attribution"].orEmpty(), Html.FROM_HTML_MODE_LEGACY)
            .toString().trim()
        OfflineMapPack(id, metadata["name"].orEmpty().take(160).ifBlank { fallbackName }, credit,
            minZoom, maxZoom, bounds[0], bounds[1], bounds[2], bounds[3], file.length(), xyz)
    }

    private fun inferBounds(db: SQLiteDatabase, z: Int, xyz: Boolean): List<Double> {
        val count = (1L shl z).toDouble()
        fun lng(col: Long) = col * 360.0 / count - 180
        fun lat(row: Long) = Math.toDegrees(atan(sinh(PI * (1 - 2 * row / count))))
        return db.rawQuery("SELECT min(tile_column),max(tile_column),min(tile_row),max(tile_row) FROM tiles WHERE zoom_level=?",
            arrayOf(z.toString())).use {
            it.moveToFirst()
            val firstX = it.getInt(0); val lastX = it.getInt(1)
            val a = offlineTileRow(z, firstX, it.getInt(2), xyz) ?: throw IOException("地图范围无效。")
            val b = offlineTileRow(z, lastX, it.getInt(3), xyz) ?: throw IOException("地图范围无效。")
            listOf(lng(firstX.toLong()), lat(maxOf(a,b) + 1L), lng(lastX + 1L), lat(minOf(a,b).toLong()))
        }
    }
}
