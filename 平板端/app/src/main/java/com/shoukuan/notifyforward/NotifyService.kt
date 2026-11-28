package com.shoukuan.notifyforward

import android.app.Notification
import android.content.Context
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 监听微信 / 支付宝的通知栏消息，把"收款到账"类通知转发到电脑上的转发服务。
 *
 * 部署：安装后到 设置 → 通知与状态栏 → 通知使用权 → 打开本应用
 */
class NotifyService : NotificationListenerService() {

    companion object {
        private const val TAG = "收款播报"

        // 微信相关包名
        private val WECHAT_PKGS = setOf("com.tencent.mm")
        // 支付宝相关包名
        private val ALIPAY_PKGS = setOf("com.eg.android.AlipayGphone")

        // 判断这句话是不是"到账"类消息（而不是退款、转账支出、朋友消息）
        private val INCOME_HINTS = listOf("收款到账", "到账", "已收款", "成功收款", "收到一笔", "收款成功")
        private val EXCLUDE_HINTS = listOf("退款", "已退回", "失败", "已取消", "提现", "转出", "付款成功", "支出", "红包已领取")

        // 金额匹配
        private val AMOUNT_REGEX = listOf(
            Regex("""(?:收款到账|到账|成功收款|收到|收款)\s*(?:金额)?\s*[¥￥:：]?\s*([\d,]+(?:\.\d{1,2})?)\s*元?"""),
            Regex("""[¥￥]\s*([\d,]+(?:\.\d{1,2})?)"""),
            Regex("""([\d,]+(?:\.\d{1,2})?)\s*元""")
        )
    }

    private val pool = Executors.newSingleThreadExecutor()

    private fun prefs() = getSharedPreferences("config", Context.MODE_PRIVATE)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            sbn ?: return
            val pkg = sbn.packageName ?: return

            val platform = when {
                WECHAT_PKGS.contains(pkg) -> "微信"
                ALIPAY_PKGS.contains(pkg) -> "支付宝"
                else -> return
            }
            if (!prefs().getBoolean("enabled", true)) return

            val extras = sbn.notification?.extras ?: return
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?: ""
            val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: ""

            val merged = "$title $text $sub".trim()
            if (merged.isEmpty()) return

            // 过滤掉非到账通知
            if (EXCLUDE_HINTS.any { merged.contains(it) }) {
                Log.d(TAG, "跳过（支出/退款类）：$merged")
                return
            }
            if (INCOME_HINTS.none { merged.contains(it) }) {
                return
            }

            val amount = parseAmount(merged)
            if (amount == null || amount <= 0) {
                Log.d(TAG, "解析不到金额：$merged")
                logLocal(platform, 0.0, merged, 0)
                return
            }

            val payer = parsePayer(merged)
            forward(platform, amount, payer, merged)
            logLocal(platform, amount, merged, 1)

        } catch (e: Exception) {
            Log.e(TAG, "处理通知出错", e)
        }
    }

    private fun parseAmount(s: String): Double? {
        for (rx in AMOUNT_REGEX) {
            rx.find(s)?.let { m ->
                val v = m.groupValues[1].replace(",", "").toDoubleOrNull()
                if (v != null && v > 0 && v < 10_000_000) return v
            }
        }
        return null
    }

    private fun parsePayer(s: String): String {
        val patterns = listOf(
            Regex("""付款方[：:]\s*([^\s，,。;；|]+)"""),
            Regex("""付款人[：:]\s*([^\s，,。;；|]+)"""),
            Regex("""来自\s*([^\s，,。;；|的]+)"""),
            Regex("""([^\s，,。;；|]{1,16})的付款""")
        )
        for (p in patterns) {
            p.find(s)?.let { m ->
                val n = m.groupValues[1].trim()
                if (n.isNotEmpty() && n != "微信" && n != "支付宝") return n
            }
        }
        return ""
    }

    private fun forward(platform: String, amount: Double, payer: String, raw: String) {
        val sp = prefs()
        val server = sp.getString("server", "") ?: ""
        val token = sp.getString("token", "") ?: ""
        if (server.isBlank()) {
            Log.w(TAG, "未配置服务器地址")
            return
        }

        pool.execute {
            var conn: HttpURLConnection? = null
            try {
                val body = JSONObject().apply {
                    put("token", token)
                    put("platform", platform)
                    put("amount", amount)
                    put("payer", payer)
                    put("title", platform)
                    put("text", raw)
                }.toString()

                conn = (URL(server).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 8000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body) }
                val code = conn.responseCode
                Log.i(TAG, "转发 $platform ¥$amount -> $code")
            } catch (e: Exception) {
                Log.e(TAG, "转发失败（离线缓存里保留）", e)
                // 失败时排队，下次成功时补发
                cacheOffline(platform, amount, payer, raw)
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun cacheOffline(platform: String, amount: Double, payer: String, raw: String) {
        try {
            val sp = prefs()
            val old = sp.getString("offline", "") ?: ""
            val item = JSONObject().apply {
                put("platform", platform); put("amount", amount); put("payer", payer); put("text", raw)
            }.toString()
            val list = if (old.isBlank()) item else "$old\n$item"
            sp.edit().putString("offline", list).apply()
        } catch (_: Exception) {
        }
    }

    private fun logLocal(platform: String, amount: Double, raw: String, ok: Int) {
        try {
            val sp = prefs()
            val old = sp.getString("log", "") ?: ""
            val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date())
            val line = "$ts | $platform | $amount | $ok | ${raw.take(60)}"
            val lines = (old.split("\n").filter { it.isNotBlank() } + line).takeLast(200)
            sp.edit().putString("log", lines.joinToString("\n")).apply()
        } catch (_: Exception) {
        }
    }
}
