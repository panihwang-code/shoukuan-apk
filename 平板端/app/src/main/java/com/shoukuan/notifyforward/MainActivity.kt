package com.shoukuan.notifyforward

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import android.text.InputType

/**
 * 主界面：填服务器地址和口令、开启通知使用权、测试、查看日志。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var etServer: EditText
    private lateinit var etToken: EditText
    private lateinit var btnSave: Button
    private lateinit var btnPerm: Button
    private lateinit var btnTest: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView

    private fun prefs() = getSharedPreferences("config", Context.MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle("收款播报")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        fun label(t: String) = TextView(this).apply {
            text = t
            textSize = 15f
            setPadding(0, 24, 0, 8)
        }

        root.addView(label("① 电脑服务器地址（含 /notify）"))
        etServer = EditText(this).apply {
            hint = "http://192.168.1.10:8765/notify"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs().getString("server", ""))
        }
        root.addView(etServer)

        root.addView(label("② 访问口令（和电脑端 config.json 里一致）"))
        etToken = EditText(this).apply {
            hint = "shoukuan2026"
            setText(prefs().getString("token", ""))
        }
        root.addView(etToken)

        btnSave = Button(this).apply {
            text = "保存设置"
            setOnClickListener {
                prefs().edit()
                    .putString("server", etServer.text.toString().trim())
                    .putString("token", etToken.text.toString().trim())
                    .apply()
                Toast.makeText(this@MainActivity, "已保存", Toast.LENGTH_SHORT).show()
                refresh()
            }
        }
        root.addView(btnSave, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 24 })

        root.addView(label("③ 开启通知使用权（必须开启，否则收不到）"))
        btnPerm = Button(this).apply {
            text = "去开启通知使用权"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "请手动到：设置→通知与状态栏→通知使用权", Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(btnPerm, LinearLayout.LayoutParams(-1, -2))

        btnTest = Button(this).apply {
            text = "发送一条测试消息"
            setOnClickListener { sendTest() }
        }
        root.addView(btnTest, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 16 })

        tvStatus = TextView(this).apply {
            textSize = 14f
            setPadding(0, 24, 0, 8)
        }
        root.addView(tvStatus)

        root.addView(label("最近记录（最多 200 条，方便排查）"))
        tvLog = TextView(this).apply {
            textSize = 11f
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(tvLog) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val sv = ScrollView(this).apply { addView(root) }
        setContentView(sv)

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun isListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.contains(packageName)
    }

    private fun refresh() {
        val perm = if (isListenerEnabled()) "✅ 通知使用权已开启" else "❌ 通知使用权未开启"
        val server = prefs().getString("server", "") ?: ""
        val srv = if (server.isBlank()) "❌ 未填服务器地址" else "✅ 服务器：$server"
        tvStatus.text = "$perm\n$srv"
        btnPerm.text = if (isListenerEnabled()) "通知使用权已开启（点此复查）" else "去开启通知使用权"
        tvLog.text = prefs().getString("log", "(暂无记录)") ?: "(暂无记录)"
    }

    private fun sendTest() {
        val server = prefs().getString("server", "") ?: ""
        if (server.isBlank()) {
            Toast.makeText(this, "先填服务器地址", Toast.LENGTH_SHORT).show()
            return
        }
        val token = prefs().getString("token", "") ?: ""
        Thread {
            try {
                val body = org.json.JSONObject().apply {
                    put("token", token)
                    put("platform", "微信")
                    put("amount", 0.01)
                    put("payer", "平板测试")
                    put("title", "微信")
                    put("text", "微信支付收款到账 ¥0.01")
                }.toString()
                val conn = java.net.URL(server).openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                java.io.OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body) }
                val code = conn.responseCode
                conn.disconnect()
                runOnUiThread {
                    Toast.makeText(this, "测试结果：HTTP $code", Toast.LENGTH_LONG).show()
                    refresh()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "连接失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}
