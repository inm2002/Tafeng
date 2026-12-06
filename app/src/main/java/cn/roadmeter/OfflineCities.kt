package cn.roadmeter

import android.content.Context
import java.io.IOException

internal data class OfflineCity(val region:MapRegion, val name:String, val center:RoutePoint)

internal fun parseOfflineCities(lines:Sequence<String>):List<OfflineCity> {
    val regions=mapRegions.associateBy { it.slug }
    return lines.mapNotNull { row->
        val fields=row.split('\t')
        if(fields.size!=5 || row.startsWith("#")) return@mapNotNull null
        val region=regions[fields[0]] ?: return@mapNotNull null
        val name=fields[1].takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val latitude=fields[2].toDoubleOrNull() ?: return@mapNotNull null
        val longitude=fields[3].toDoubleOrNull() ?: return@mapNotNull null
        if(latitude !in -85.05112878..85.05112878 || longitude !in -180.0..180.0) return@mapNotNull null
        OfflineCity(region,name,RoutePoint(latitude,longitude))
    }.distinctBy { it.region.slug to it.name }.toList()
}

internal fun readOfflineCities(context:Context):List<OfflineCity> = try {
    context.assets.open("map/city-centers.tsv").bufferedReader().useLines(::parseOfflineCities)
} catch (_:IOException) {emptyList()}
