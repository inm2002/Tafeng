package cn.roadmeter

import java.util.Locale

/** Labels describe the output locale, never the language of the reference recording. */
internal fun voicePackLanguageName(tag:String,includeRegion:Boolean=true):String {
    val locale=Locale.forLanguageTag(tag)
    val language=when(locale.language) {
        "zh" -> "中文"
        "en" -> "英语"
        "ja" -> "日语"
        "es" -> "西班牙语"
        "ar" -> "阿拉伯语"
        "ko" -> "韩语"
        "fr" -> "法语"
        "de" -> "德语"
        "it" -> "意大利语"
        "pt" -> "葡萄牙语"
        "ru" -> "俄语"
        "yue" -> "粤语"
        else -> locale.getDisplayLanguage(Locale.SIMPLIFIED_CHINESE).ifBlank {"未标注语言"}
    }
    if(!includeRegion)return language
    val region=when(locale.country) {
        "CN" -> if(locale.language=="zh") "中国大陆" else "中国"
        "TW" -> "台湾"
        "HK" -> "香港"
        else -> locale.getDisplayCountry(Locale.SIMPLIFIED_CHINESE)
    }
    return if(region.isBlank())language else "$language（$region）"
}
