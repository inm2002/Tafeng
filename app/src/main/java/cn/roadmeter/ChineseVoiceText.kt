package cn.roadmeter

/** ZipVoice's lexicon does not normalize Arabic numbers. Keep every supplied decimal digit. */
internal object ChineseVoiceText {
    private const val digits="零一二三四五六七八九"
    private val number=Regex("[+-]?[0-9]+(?:\\.[0-9]+)?")
    private val cadencePerMinute=Regex("踏频每分钟([0-9零〇一二两三四五六七八九十百千点.]+)转")
    // Only for target audio. Do not apply to UI, pack lookup, or reference transcripts.
    fun forSynthesis(text:String):String = text
        .replace(cadencePerMinute) {"榻频每分钟${it.groupValues[1]}撰"}
        .replace("功率", "功律").replace("心率", "心律")
        .replace("骑行", "骑型").replace("踏频", "榻频").replace("转每分钟", "撰每分钟")

    private val advanceMeters=Regex("^前方([1-9][0-9]{0,3})米")
    private val roundaboutExit=Regex("进入环岛，从第([1-9][0-9]?)个出口驶出(?=。?$)")
    fun forNavigation(text:String):String = roundaboutExit.replace(advanceMeters.replace(text) {
        "前方"+integer(it.groupValues[1].toInt())+"米"
    }) { "进入环岛，从第"+integer(it.groupValues[1].toInt())+"个出口驶出" }

    fun normalize(text:String):String {
        require(text.none { it in "<>[]{}" || it=='\u0000' }) { "参考文字请使用普通文字和标点" }
        require(text.length<=240) { "文字过长，请缩短后重试" }
        return number.replace(text) { match ->
            val raw=match.value
            val sign=when(raw.first()) { '-'->"负";'+'->"正";else->"" }
            val unsigned=raw.removePrefix("-").removePrefix("+")
            val parts=unsigned.split('.',limit=2)
            val integerDigits=parts[0]
            val spoken=when {
                integerDigits.length>8 || integerDigits.length>1 && integerDigits.startsWith('0') -> integerDigits.map { digits[it-'0'] }.joinToString("")
                else -> integer(integerDigits.toInt())
            }
            sign+spoken+if(parts.size==2) "点"+parts[1].map { digits[it-'0'] }.joinToString("") else ""
        }
    }
    private fun integer(n:Int):String {
        if(n==0)return "零"
        if(n<10000)return group(n)
        val high=n/10000;val low=n%10000
        return group(high)+"万"+when { low==0->"";low<1000->"零"+group(low,false);else->group(low,false) }
    }
    private fun group(n:Int,dropLeadingOne:Boolean=true):String {
        val units=arrayOf("","十","百","千")
        val out=StringBuilder();var gap=false
        for(power in 3 downTo 0) {
            val divisor=when(power) {3->1000;2->100;1->10;else->1}
            val d=n/divisor%10
            if(d==0) { if(out.isNotEmpty())gap=true;continue }
            if(gap)out.append('零')
            gap=false
            if(!(dropLeadingOne && d==1 && power==1 && out.isEmpty()))out.append(digits[d])
            out.append(units[power])
        }
        return out.toString()
    }
}
