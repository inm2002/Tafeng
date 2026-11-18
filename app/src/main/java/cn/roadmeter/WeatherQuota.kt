package cn.roadmeter

import java.time.Instant
import java.time.ZoneOffset

internal const val defaultWeatherDailyLimit = 120
internal const val defaultWeatherMonthlyLimit = 3000
internal const val maxWeatherLimit = 10_000_000

internal data class WeatherQuotaUsage(
    val dayUsed: Int, val monthUsed: Int, val dailyLimit: Int, val monthlyLimit: Int
) {
    private val dayNear get() = dayUsed.toLong() * 5 >= dailyLimit.toLong() * 4
    private val monthNear get() = monthUsed.toLong() * 5 >= monthlyLimit.toLong() * 4
    private val dayFull get() = dayUsed >= dailyLimit
    private val monthFull get() = monthUsed >= monthlyLimit
    val blocked get() = dayFull || monthFull
    val notice: String? get() = when {
        dayFull && monthFull -> "今日和本月和风次数已达上限，下次刷新使用备用天气"
        monthFull -> "本月和风次数已达上限，下次刷新使用备用天气"
        dayFull -> "今日和风次数已达上限，下次刷新使用备用天气"
        dayNear && monthNear -> "和风额度将满，今日剩 ${dailyLimit-dayUsed} 次，本月剩 ${monthlyLimit-monthUsed} 次"
        monthNear -> "和风额度将满，本月剩 ${monthlyLimit-monthUsed} 次"
        dayNear -> "和风额度将满，今日剩 ${dailyLimit-dayUsed} 次"
        else -> null
    }
    // Keep the rider's notice stable as remaining requests tick down within the same threshold.
    val rideNotice: String? get() = when {
        blocked -> notice
        dayNear && monthNear -> "今日和本月和风额度即将用完"
        monthNear -> "本月和风额度即将用完"
        dayNear -> "今日和风额度即将用完"
        else -> null
    }
}

/** Fixed local budget windows keep travel or a change of device time zone from resetting usage. */
internal data class WeatherCounters(val day: Long, val month: Long, val dayUsed: Int, val monthUsed: Int) {
    fun at(time: Instant): WeatherCounters {
        val date = time.atOffset(ZoneOffset.ofHours(8)).toLocalDate()
        val today = date.toEpochDay()
        val thisMonth = 12L * date.year + date.monthValue
        // Moving the clock backwards must not reopen an exhausted budget.
        return WeatherCounters(maxOf(day,today), maxOf(month,thisMonth),
            if (today > day) 0 else dayUsed, if (thisMonth > month) 0 else monthUsed)
    }

    fun usage(dailyLimit: Int, monthlyLimit: Int) = WeatherQuotaUsage(dayUsed, monthUsed, dailyLimit, monthlyLimit)

    fun reserve(dailyLimit: Int, monthlyLimit: Int): WeatherCounters? {
        if (usage(dailyLimit, monthlyLimit).blocked) return null
        return copy(dayUsed = dayUsed + 1, monthUsed = monthUsed + 1)
    }
}
