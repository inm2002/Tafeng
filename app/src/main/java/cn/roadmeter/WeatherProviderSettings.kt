package cn.roadmeter

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class WeatherProviderConfig(
    val host: String, val configured: Boolean, val revision: Long,
    val intervalMinutes: Int, val dailyLimit: Int, val monthlyLimit: Int
) {
    fun refreshIntervalMinutes(riding: Boolean) = if (riding && configured) intervalMinutes else 15
}

internal class WeatherProviderSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("weather_provider", Context.MODE_PRIVATE)

    fun config(): WeatherProviderConfig = synchronized(lock) {
        val host = prefs.getString("host", "").orEmpty()
        WeatherProviderConfig(host, host.isNotEmpty() && prefs.contains("secret"), prefs.getLong("revision", 0),
            prefs.getInt("interval", 15), prefs.getInt("dayLimit", defaultWeatherDailyLimit),
            prefs.getInt("monthLimit", defaultWeatherMonthlyLimit))
    }

    /** Register before reading the initial state. Returned lambda also keeps the listener strongly referenced. */
    fun observeConfig(onChanged: () -> Unit): () -> Unit = observe(false, onChanged)
    fun observeUsage(onChanged: () -> Unit): () -> Unit = observe(true, onChanged)
    private fun observe(includeUsage: Boolean, onChanged: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "revision" || (includeUsage && (key == "dayUsed" || key == "day"))) onChanged()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /** For IO callers only. A revoked or missing Keystore key leaves the legacy weather source available. */
    fun apiKey(): String? = apiKey(config().revision)
    fun apiKey(expectedRevision: Long): String? = synchronized(lock) {
        if (prefs.getLong("revision", 0) != expectedRevision) return null
        val encoded = prefs.getString("secret", null) ?: return null
        runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
            cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    /** A null replacement keeps the current credential. A host change always needs a freshly entered key. */
    fun save(rawHost: String, replacement: String?, interval: Int, dayLimit: Int, monthLimit: Int): Boolean =
        synchronized(lock) {
            val host = normalizeQWeatherHost(rawHost) ?: return false
            if (interval !in listOf(10, 15) || dayLimit !in 1..maxWeatherLimit || monthLimit !in 1..maxWeatherLimit) return false
            val previous = config()
            if (replacement == null && (!previous.configured || host != previous.host)) return false
            val editor = prefs.edit()
            if (replacement != null) {
                if (!validWeatherApiKey(replacement)) return false
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key(true))
                check(cipher.iv.size == 12)
                val encrypted = cipher.iv + cipher.doFinal(replacement.toByteArray(Charsets.UTF_8))
                editor.putString("secret", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            }
            editor.putString("host", host).putInt("interval", interval).putInt("dayLimit", dayLimit)
                .putInt("monthLimit", monthLimit).putLong("revision", previous.revision + 1).commit()
        }

    fun remove(): Boolean = synchronized(lock) {
        prefs.edit().remove("secret").remove("host").putLong("revision", config().revision + 1).commit()
    }

    private fun counters() = WeatherCounters(prefs.getLong("day", Long.MIN_VALUE), prefs.getLong("month", Long.MIN_VALUE),
        prefs.getInt("dayUsed", 0), prefs.getInt("monthUsed", 0)).at(Instant.now())

    fun usage(): WeatherQuotaUsage = synchronized(lock) {
        val config = config()
        counters().usage(config.dailyLimit, config.monthlyLimit)
    }

    /** Commit the reservation before sending each HTTP request, counting unsuccessful and interrupted attempts too. */
    fun reserve(): Boolean = reserve(config().revision)
    fun reserve(expectedRevision: Long): Boolean = synchronized(lock) {
        val config = config()
        if (!config.configured || config.revision != expectedRevision) return false
        val next = counters().reserve(config.dailyLimit, config.monthlyLimit) ?: return false
        prefs.edit().putLong("day", next.day).putLong("month", next.month)
            .putInt("dayUsed", next.dayUsed).putInt("monthUsed", next.monthUsed).commit()
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    companion object {
        private const val keyAlias = "cn.roadmeter.weather.provider"
        private val lock = Any()
    }
}

internal fun validWeatherApiKey(value: String) = value.length in 16..128 &&
    value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
