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

/** A name can identify a road package without having a verified centre for local elevation. */
internal data class OfflineLocality(val region:MapRegion,val fullName:String,val parent:String,
    val city:OfflineCity?) {
    val name=fullName.removeSuffix("市")
    val key="${region.slug}-$parent-$fullName"
    private val shortParent=parent.removeSuffix("市")
    private val shortName=if(fullName.length>2 && fullName.last() in "市区县旗")fullName.dropLast(1) else fullName

    enum class Match { EXACT, PARTIAL, NONE }

    fun match(query:String):Match {
        // A county can start with its parent city's name (承德县 in 承德市).
        if(query==fullName || query==shortName)return Match.EXACT
        val term=when {
            parent.isEmpty() -> query
            query.startsWith(parent) -> query.substring(parent.length)
            query.startsWith(shortParent) -> query.substring(shortParent.length)
            else -> query
        }
        return when {
            term.isEmpty() -> Match.NONE
            term==fullName || term==shortName -> Match.EXACT
            fullName.contains(term) -> Match.PARTIAL
            else -> Match.NONE
        }
    }
}

internal class OfflinePlaceIndex(val centers:List<OfflineCity>,lines:Sequence<String> = emptySequence()) {
    val locations:List<OfflineLocality> = buildList<OfflineLocality> {
        val regions=mapRegions.associateBy {it.slug}
        val remaining=centers.associateBy {it.region.slug to it.name}.toMutableMap()
        for(line in lines) {
            val fields=line.split('\t')
            if(fields.size!=3)continue
            val (slug,parent,names)=fields
            val region=regions[slug] ?: continue
            fun addName(name:String,city:String) {
                if(name.isBlank())return
                val center=remaining.remove(slug to name.removeSuffix("市"))
                add(OfflineLocality(region,name,city,center))
            }
            addName(parent,"")
            for(name in names.split(' '))addName(name,parent)
        }
        for(city in remaining.values)if(city.name!=city.region.name)
            add(OfflineLocality(city.region,city.name+"市","",city))
    }.distinctBy {it.key}
}

internal fun readOfflinePlaceIndex(context:Context):OfflinePlaceIndex {
    val centers=try {
        context.assets.open("map/city-centers.tsv").bufferedReader().useLines(::parseOfflineCities)
    } catch (_:IOException) {emptyList()}
    return try {
        context.assets.open("map/place-names.tsv").bufferedReader().useLines {OfflinePlaceIndex(centers,it)}
    } catch (_:IOException) {OfflinePlaceIndex(centers)}
}

internal data class OfflinePlaceMatches(val cities:List<OfflineLocality>,val regions:List<MapRegion>)

private val provinceSuffixes=listOf("省","市","壮族自治区","回族自治区","维吾尔自治区","自治区","特别行政区")

internal fun searchOfflinePlaces(query:String,index:OfflinePlaceIndex):OfflinePlaceMatches {
    val text=query.filterNot(Char::isWhitespace)
    if(text.isEmpty())return OfflinePlaceMatches(emptyList(),mapRegions)
    val province=mapRegions.firstOrNull {text.startsWith(it.name)}
    val local=if(province==null)text else text.removePrefix(province.name).let {rest->
        provinceSuffixes.firstOrNull {rest.startsWith(it)}?.let(rest::removePrefix) ?: rest
    }
    val exact=mutableListOf<OfflineLocality>()
    val partial=mutableListOf<OfflineLocality>()
    for(place in index.locations) {
        // A district or its parent can begin with another province's name (河北区, 海南藏族自治州).
        if(place.fullName==text || province!=null && place.parent.isNotEmpty() &&
            text.startsWith(place.parent) && place.match(text)==OfflineLocality.Match.EXACT) {
            exact.add(place)
            continue
        }
        if(province!=null && province!=place.region)continue
        when(place.match(local)) {
            OfflineLocality.Match.EXACT -> exact.add(place)
            OfflineLocality.Match.PARTIAL -> partial.add(place)
            OfflineLocality.Match.NONE -> Unit
        }
    }
    if(exact.isEmpty() && province!=null && local.isEmpty())return OfflinePlaceMatches(emptyList(),listOf(province))
    val matches=exact.ifEmpty {partial}.sortedBy {it.name}
    val regions=mapRegions.filter {region->
        region.matchesPlace(text) && (region.name.contains(text) || matches.none {it.region==region})
    }
    return OfflinePlaceMatches(matches,regions)
}
