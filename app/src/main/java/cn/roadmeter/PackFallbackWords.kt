package cn.roadmeter

/** System speech when a localized offline pack does not contain the exact reading. */
internal class PackFallbackWords(
    private val patterns:List<String>,val durationLabel:String,val separator:String,
    val events:List<String>,private val decimalMark:String="."
) {
    // The optional singular/plural forms share the number slot.
    fun reading(index:Int,amount:String):String {
        val forms=patterns[index].split('|')
        val pattern=if(amount.removeSuffix(".0")=="1")forms.first() else forms.last()
        return pattern.replace("#",amount.replace(".",decimalMark))
    }

    companion object {
        val byLanguage=mapOf(
            "ja" to PackFallbackWords(listOf("走行距離は#キロメートル","平均速度は時速#キロメートル","パワーは#ワット",
                "心拍数は毎分#拍","ケイデンスは毎分#回転","#時間","#分","#秒"),"走行時間は","",
                listOf("ライドを開始しました","ライドを一時停止しました","ライドを再開しました","ライドを終了しました",
                    "ラップを記録しました","パワーメーターの接続が切れました","心拍センサーの接続が切れました",
                    "ケイデンスが目標より低くなっています", "ケイデンスが目標より高くなっています", "パワーメーターの電池残量が少なくなっています", "心拍センサーの電池残量が少なくなっています")),
            "en" to PackFallbackWords(listOf("Distance, # kilometer|Distance, # kilometers",
                "Average speed, # kilometer per hour|Average speed, # kilometers per hour","Power, # watt|Power, # watts",
                "Heart rate, # beat per minute|Heart rate, # beats per minute","Cadence, # revolution per minute|Cadence, # revolutions per minute",
                "# hour|# hours","# minute|# minutes","# second|# seconds"),"Ride time, "," ",
                listOf("Ride started","Ride paused","Ride resumed","Ride finished","Lap recorded","Power meter disconnected","Heart rate sensor disconnected",
                    "Cadence below target", "Cadence above target", "Power meter battery low", "Heart rate sensor battery low")),
            "es" to PackFallbackWords(listOf("Distancia, un kilómetro|Distancia, # kilómetros","Velocidad media, un kilómetro por hora|Velocidad media, # kilómetros por hora",
                "Potencia, un vatio|Potencia, # vatios","Frecuencia cardíaca, un latido por minuto|Frecuencia cardíaca, # latidos por minuto",
                "Cadencia, una revolución por minuto|Cadencia, # revoluciones por minuto","una hora|# horas","un minuto|# minutos","un segundo|# segundos"),"Tiempo de recorrido, "," ",
                listOf("Recorrido iniciado","Recorrido en pausa","Recorrido reanudado","Recorrido terminado","Vuelta registrada","Potenciómetro desconectado","Sensor cardíaco desconectado",
                    "Cadencia por debajo del objetivo", "Cadencia por encima del objetivo", "Batería baja del potenciómetro", "Batería baja del sensor de frecuencia cardíaca"),","),
            "ar" to PackFallbackWords(listOf("المسافة بالكيلومترات، #","متوسط السرعة بالكيلومترات في الساعة، #",
                "القدرة بالواط، #","معدل ضربات القلب بالنبضات في الدقيقة، #","معدل دوران الدواسات بالدورات في الدقيقة، #",
                "عدد الساعات #","عدد الدقائق #","عدد الثواني #"),"مدة الرحلة، ","، ",
                listOf("بدأت الرحلة","تم إيقاف الرحلة مؤقتا","تم استئناف الرحلة","انتهت الرحلة","تم تسجيل لفة","انقطع اتصال مقياس القدرة","انقطع اتصال مستشعر القلب",
                    "معدل دوران الدواسات أقل من الهدف", "معدل دوران الدواسات أعلى من الهدف", "بطارية مقياس القدرة منخفضة", "بطارية مستشعر ضربات القلب منخفضة"),"٫")
        )
    }
}
