package cn.roadmeter

import android.content.res.AssetManager
import org.json.JSONObject
import org.mapsforge.map.rendertheme.StreamRenderTheme

/** Both renderers take their colours from the standard map bundled with this APK. */
internal fun tafengMapTheme(assets: AssetManager, dark: Boolean, rideNames: Boolean): StreamRenderTheme {
    fun asset(path: String) = assets.open("map/$path").bufferedReader().use { it.readText() }
    val style = if (dark) "online-dark.json" else "online-positron.json"
    val layers = JSONObject(asset(style)).getJSONArray("layers")
    val paints = (0 until layers.length()).map(layers::getJSONObject)
        .associate { it.getString("id") to it.optJSONObject("paint") }
    fun color(layer: String, property: String) = requireNotNull(paints[layer]).getString(property)
    fun fill(layer: String) = color(layer, "fill-color")
    fun line(layer: String) = color(layer, "line-color")
    val city = if (dark) "place_city" else "label_city"
    val town = if (dark) "place_town" else "label_town"
    val values = mapOf(
        "roadNameMax" to if (rideNames) (rideNamesZoom - 1).toString() else "21",
        "land" to color("background", "background-color"),
        "residential" to fill("landuse_residential"),
        "park" to fill(if (dark) "landuse_park" else "park"),
        "wood" to fill("landcover_wood"),
        "water" to fill("water"),
        "river" to line("waterway"),
        "building" to fill("building"),
        "rail" to line("railway"),
        "minor" to line("highway_minor"),
        "path" to line("highway_path"),
        "majorCase" to line("highway_major_casing"),
        "major" to line("highway_major_inner"),
        "motorCase" to line("highway_motorway_casing"),
        "motor" to line("highway_motorway_inner"),
        "city" to color(city, "text-color"),
        "label" to color(town, "text-color"),
        "waterLabel" to color(if (dark) "water_name" else "water_name_point_label", "text-color"),
        "halo" to color(town, "text-halo-color")
    )
    val xml = Regex("@([A-Za-z]+)").replace(asset("tafeng-mapsforge.xml")) {
        values.getValue(it.groupValues[1])
    }
    return StreamRenderTheme("", xml.byteInputStream())
}
