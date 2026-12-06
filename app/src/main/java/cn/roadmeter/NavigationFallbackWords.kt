package cn.roadmeter

/** Only known maneuver IDs can be translated. A place or street name stays in the source language. */
internal object NavigationFallbackWords {
    private val languages=listOf("ja","en","es","ar")
    private val words=mapOf(
        "left" to listOf("左折です","turn left","gira a la izquierda","انعطف يسارا"),
        "right" to listOf("右折です","turn right","gira a la derecha","انعطف يمينا"),
        "straight" to listOf("直進です","continue straight","sigue recto","تابع مباشرة"),
        "sharp_left" to listOf("大きく左折します","turn sharply left","gira en ángulo cerrado a la izquierda","انعطف يسارا بحدة"),
        "sharp_right" to listOf("大きく右折します","turn sharply right","gira en ángulo cerrado a la derecha","انعطف يمينا بحدة"),
        "bend_left" to listOf("道なりに左カーブです","follow the bend to the left","sigue la curva a la izquierda","اتبع المنعطف إلى اليسار"),
        "bend_right" to listOf("道なりに右カーブです","follow the bend to the right","sigue la curva a la derecha","اتبع المنعطف إلى اليمين"),
        "uturn" to listOf("Uターンします","make a U-turn","da la vuelta","استدر للخلف"),
        "fork_left" to listOf("分岐を左へ","keep left at the fork","mantente a la izquierda en la bifurcación","الزم اليسار عند التفرع"),
        "fork_right" to listOf("分岐を右へ","keep right at the fork","mantente a la derecha en la bifurcación","الزم اليمين عند التفرع"),
        "roundabout" to listOf("ラウンドアバウトに入ります","enter the roundabout","entra en la rotonda","ادخل الدوار"),
        "roundabout_exit" to listOf("ラウンドアバウトの#番目の出口を出ます","at the roundabout, take exit #","en la rotonda, toma la salida número #","عند الدوار اسلك المخرج رقم #"),
        "exit_roundabout" to listOf("ラウンドアバウトを出ます","exit the roundabout","sal de la rotonda","اخرج من الدوار"),
        "joined" to listOf("ルートに入りました","you’re on the route","has entrado en la ruta","دخلت المسار"),
        "offroute" to listOf("ルートを外れました","off course","te has desviado de la ruta","خرجت عن المسار"),
        "further" to listOf("元のルートに戻ってください","return to the route","vuelve a la ruta","عد إلى المسار"),
        "rejoin" to listOf("ルートに戻りました","back on course","has vuelto a la ruta","عدت إلى المسار"),
        "arrived" to listOf("目的地に到着しました","you’ve arrived at your destination","has llegado a tu destino","وصلت إلى وجهتك"),
        "segment.start" to listOf("セグメントの計測を開始します","segment started","empieza el cronometraje del segmento","بدأ توقيت المقطع"),
        "segment.finish" to listOf("セグメントを完走しました","segment complete","segmento completado","اكتمل المقطع"),
        "segment.interrupted" to listOf("セグメントの計測を中断しました","segment timing interrupted","se ha interrumpido el cronometraje del segmento","توقف توقيت المقطع")
    )
    fun sentence(language:String,key:String,distance:String?,ahead:Boolean):String? {
        val index=languages.indexOf(language)
        if(index<0)return null
        val exit=key.removePrefix("roundabout_").toIntOrNull()?.takeIf {key.startsWith("roundabout_") && it in 1..30}
        val template=words[if(exit==null)key else "roundabout_exit"]?.get(index) ?: return null
        val action=if(exit==null)template else template.replace("#",exit.toString())
        val phrase=when {
            !ahead -> action
            language=="ja" -> (distance?.let {"${it}メートル先、"} ?: "この先、")+action
            language=="en" -> (distance?.let {"in $it meters, "} ?: "ahead, ")+action
            language=="es" -> (distance?.let {"en $it metros, "} ?: "más adelante, ")+action
            else -> (distance?.let {"بعد $it متر، "} ?: "أمامك، ")+action
        }
        return phrase.replaceFirstChar {it.uppercaseChar()} + if(language=="ja")"。" else "."
    }
}
