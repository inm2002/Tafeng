package cn.roadmeter

import android.content.Context
import org.json.JSONObject
import kotlin.math.ceil

private val regionCities=mapOf(
    "sichuan" to "成都 绵阳 乐山 都江堰 雅安 康定 自贡 宜宾 南充 德阳 攀枝花",
    "zhejiang" to "杭州 宁波 温州 绍兴 金华 湖州 嘉兴 台州 舟山 丽水 衢州",
    "guangdong" to "广州 深圳 佛山 珠海 东莞 惠州 中山 汕头 江门 韶关 肇庆",
    "jiangsu" to "南京 苏州 无锡 常州 徐州 南通 扬州 镇江 盐城 泰州 淮安 宿迁 连云港",
    "shandong" to "济南 青岛 烟台 威海 临沂 泰安 淄博", "hubei" to "武汉 宜昌 襄阳 十堰",
    "hunan" to "长沙 张家界 株洲 湘潭 衡阳", "anhui" to "合肥 黄山 芜湖",
    "fujian" to "福州 厦门 泉州 漳州", "yunnan" to "昆明 大理 丽江 香格里拉",
    "guizhou" to "贵阳 遵义 安顺", "hebei" to "石家庄 张家口 秦皇岛 保定 唐山",
    "henan" to "郑州 洛阳 开封", "shanxi" to "太原 大同 晋中", "shaanxi" to "西安 延安 宝鸡",
    "heilongjiang" to "哈尔滨 齐齐哈尔", "jilin" to "长春 延吉", "liaoning" to "沈阳 大连 丹东",
    "jiangxi" to "南昌 赣州 九江 景德镇", "guangxi" to "南宁 桂林 柳州 北海",
    "gansu" to "兰州 敦煌 张掖", "qinghai" to "西宁 格尔木", "ningxia" to "银川 中卫",
    "tibet" to "拉萨 林芝 日喀则", "xinjiang" to "乌鲁木齐 喀什 伊宁 阿勒泰",
    "inner-mongolia" to "呼和浩特 包头 鄂尔多斯", "taiwan" to "台北 台中 台南 高雄 花莲",
    "hainan" to "海口 三亚"
)
internal fun MapRegion.matchesPlace(query:String):Boolean {
    val term=query.trim().removeSuffix("市").removeSuffix("省")
    return name.contains(term) || slug.contains(term,true) || regionCities[slug]?.split(' ')?.any {it.contains(term)}==true
}
private class RegionRing(val points:List<RoutePoint>) {
    val west=points.minOf {it.lon};val east=points.maxOf {it.lon}
    val south=points.minOf {it.lat};val north=points.maxOf {it.lat}
    fun contains(p:RoutePoint):Boolean {
        if(p.lon !in west..east || p.lat !in south..north)return false
        var inside=false;var a=points.last()
        for(b in points) {
            if((a.lat>p.lat)!=(b.lat>p.lat) && p.lon<(b.lon-a.lon)*(p.lat-a.lat)/(b.lat-a.lat)+a.lon) inside=!inside
            a=b
        }
        return inside
    }
}
internal class MapRegionIndex private constructor(private val boundary:Map<MapRegion,List<RegionRing>>) {
    fun at(p:RoutePoint) = boundary.entries.firstOrNull { (_,rings)->rings.count {it.contains(p)} % 2 == 1 }?.key

    fun center(region:MapRegion):RoutePoint? {
        val ring=boundary[region]?.maxByOrNull { (it.east-it.west)*(it.north-it.south) } ?: return null
        return RoutePoint((ring.north+ring.south)/2,(ring.west+ring.east)/2)
    }

    companion object {
        @Volatile private var cache:MapRegionIndex?=null
        fun load(context:Context):MapRegionIndex=cache ?: synchronized(this) {
            cache ?: read(context).also {cache=it}
        }
        private fun read(context:Context):MapRegionIndex {
            val data=context.assets.open("map/region-coverage.json").bufferedReader().use {JSONObject(it.readText())}
            return MapRegionIndex(mapRegions.associateWith { region ->
                val rings = data.getJSONArray(region.slug)
                (0 until rings.length()).map { ringIndex ->
                    val coordinates = rings.getJSONArray(ringIndex)
                    RegionRing((0 until coordinates.length()).map { pointIndex ->
                        val point = coordinates.getJSONArray(pointIndex)
                        RoutePoint(point.getDouble(1), point.getDouble(0))
                    })
                }
            })
        }
    }
    fun matches(p:RoutePoint)=boundary.filterValues {rings->rings.count {it.contains(p)}%2==1}.keys
}

internal fun recommendedRegions(context:Context,course:BikeCourse,outsideCatalog:()->Unit={}):List<MapRegion> {
    val index=MapRegionIndex.load(context)
    val result=linkedSetOf<MapRegion>()
    fun visit(p:RoutePoint) {
        val matches=index.matches(p)
        result.addAll(matches)
        if(matches.isEmpty())outsideCatalog()
    }
    for(line in course.segments) {
        var previous:RoutePoint?=null
        for((i,p) in line.withIndex()) {
            val last=previous
            if(last!=null) {
                val km=weatherDistanceKm(last.lat,last.lon,p.lat,p.lon)
                if(km<0.5 && i!=line.lastIndex)continue
                val steps=ceil(km).toInt().coerceIn(1,500)
                val delta=((p.lon-last.lon+540)%360)-180
                for(j in 1 until steps)visit(RoutePoint(last.lat+(p.lat-last.lat)*j/steps,((last.lon+delta*j/steps+540)%360)-180))
            }
            visit(RoutePoint(p.lat,p.gpsLongitude()));previous=p
        }
    }
    return result.toList()
}
