package cn.roadmeter.sensorsim

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.*

class PeripheralActivity : Activity() {
    private lateinit var peripheral: Peripheral
    private lateinit var state: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var settings: Button
    private lateinit var coast: Switch
    private lateinit var silence: Switch
    private lateinit var content: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(28,40,40)
        window.navigationBarColor = Color.rgb(28,40,40)
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(18)
            setPadding(p,p,p,p)
        }
        scroll.addView(content)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            scroll.setOnApplyWindowInsetsListener { view, i ->
                val bars = i.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
                i
            }
        }
        setContentView(scroll)
        label("蓝牙测试外设",26,true)
        label("在第二部 Android 手机上打开本页，并保持前台。骑行手机从「设备」连接这里广播的模拟功率计与心率设备。",16)
        state = label("尚未广播",17,true)
        state.setBackgroundColor(Color.rgb(227,239,235))
        state.setPadding(dp(14),dp(14),dp(14),dp(14))
        peripheral = Peripheral(applicationContext) { update(it) }
        start = button("开始广播") { requestAndStart() }
        stop = button("断开并停止广播") { peripheral.stop() }
        coast = toggle("滑行 · 功率切为 0 W") { peripheral.coasting = it }
        silence = toggle("暂停功率通知 · 心率继续") { peripheral.silencePower = it }
        label("连接步骤",19,true)
        label("1. 在此手机开始广播。\n2. 骑行手机分别扫描功率计与心率设备，两项选择相同地址。\n3. 确认功率 175–200 W、心率 136–147 bpm、踏频 60 rpm。可切换滑行或暂停功率通知，观察平台的重连表现。",15)
        label("停止广播会断开同一物理链路上的两个角色。再次开始广播后可检查两项重连。部分系统会更换广播地址，可重新扫描。",14)
        settings = button("手机蓝牙设置") {
            runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                .onFailure { update("请在手机系统设置中打开蓝牙。") }
        }
        update("尚未广播")
    }

    private fun label(text: String, size: Int, bold: Boolean = false): TextView = TextView(this).also {
        it.text = text
        it.textSize = size.toFloat()
        it.setTextColor(Color.rgb(25,41,39))
        if (bold) it.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD)
        it.setPadding(0,dp(5),0,dp(8))
        content.addView(it)
    }
    private fun button(text: String, click: () -> Unit): Button = Button(this).also {
        it.text = text
        it.isAllCaps = false
        it.minHeight = dp(48)
        it.setOnClickListener { click() }
        content.addView(it)
    }
    private fun toggle(text: String, changed: (Boolean)->Unit): Switch = Switch(this).also {
        it.text = text
        it.minHeight = dp(50)
        it.setOnCheckedChangeListener { _,on -> changed(on) }
        content.addView(it)
    }
    private fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()

    private fun requestAndStart() {
        val missing = permissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) peripheral.start() else requestPermissions(missing.toTypedArray(),2)
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,results)
        if (requestCode != 2) return
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) peripheral.start()
        else update("需要附近设备权限才能广播。可在系统应用权限中开启后重试。")
    }
    private fun update(text: String) {
        state.text = text
        val running = peripheral.active
        start.isEnabled = !running
        stop.isEnabled = running
        settings.visibility = if (running) View.GONE else View.VISIBLE
        if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    override fun onStop() {
        if (peripheral.active) peripheral.stop("测试页已离开前台，广播已停止。")
        super.onStop()
    }
}
