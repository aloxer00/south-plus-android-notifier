package com.southplus.watch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Đẩy thông báo về điện thoại qua Telegram Bot / Webhook (Discord, Slack, ...). */
object Push {
    class HttpEx(val code: Int, msg: String) : Exception(msg)

    suspend fun telegram(token: String, chatId: String, htmlText: String, proxy: String) {
        val url = "https://api.telegram.org/bot$token/sendMessage"
        val html = JSONObject().put("chat_id", chatId).put("text", htmlText)
            .put("parse_mode", "HTML").put("disable_web_page_preview", true).toString()
        val plain = JSONObject().put("chat_id", chatId).put("text", plainOf(htmlText))
            .put("disable_web_page_preview", true).toString()
        postReliable(url, html, plain, proxy)
    }

    suspend fun webhook(url: String, text: String, proxy: String) {
        val p = JSONObject().put("content", plainOf(text)).put("text", plainOf(text)).toString()
        postReliable(url, p, null, proxy)
    }

    fun htmlEsc(s: String?): String =
        (s ?: "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun plainOf(htmlText: String): String =
        Regex("<.*?>").replace(htmlText, "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    private fun routes(proxyStr: String): List<OkHttpClient> {
        val list = ArrayList<OkHttpClient>()
        try {
            val pc = Checker.parseProxy(proxyStr)
            if (pc != null) {
                val b = Checker.shared.newBuilder().callTimeout(10, TimeUnit.SECONDS)
                Checker.applyProxy(b, pc)
                list.add(b.build())
            }
        } catch (e: Exception) {
        }
        list.add(Checker.shared.newBuilder().callTimeout(10, TimeUnit.SECONDS).build())
        return list
    }

    private fun postJson(c: OkHttpClient, url: String, json: String) {
        val body = json.toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url(url).post(body).build()
        c.newCall(req).execute().use { r ->
            if (r.code >= 300) {
                val b = Checker.shorten(r.body?.string(), 160)
                throw HttpEx(r.code, "HTTP ${r.code}: $b")
            }
        }
    }

    private suspend fun postReliable(url: String, json: String, plainJson: String?, proxyStr: String) {
        withContext(Dispatchers.IO) {
            var last: Exception? = null
            val rs = routes(proxyStr)
            for (attempt in 0 until 3) {
                for (c in rs) {
                    try {
                        postJson(c, url, json)
                        return@withContext
                    } catch (e: HttpEx) {
                        last = e
                        if (e.code == 400 && plainJson != null) {
                            // Telegram từ chối HTML -> gửi lại dạng văn bản thường
                            postJson(c, url, plainJson)
                            return@withContext
                        }
                        if (e.code == 401 || e.code == 403 || e.code == 404) throw e
                    } catch (e: IOException) {
                        last = e
                    }
                }
                delay(1500L * (attempt + 1))
            }
            throw last ?: Exception("Không gửi được tin nhắn")
        }
    }
}
