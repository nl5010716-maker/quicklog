package com.sea.quicklog

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * 最小的「OpenAI 兼容」流式客户端 —— 只用 JDK 自带的 HttpURLConnection，不引第三方库
 * （省 1MB APK，也避免和别的依赖打架）。
 *
 * 两点为「反应快」做的处理：
 *  1. 默认带 `"thinking": {"type":"disabled"}`。GLM-4.7 / deepseek-flash 默认开思考模式，
 *     首字要等好几秒；聊天场景关掉更划算。
 *  2. 万一某家接口不认这个字段（400 且报 unknown/invalid），自动去掉它重发一次 ——
 *     自定义第三方接口/本地 Ollama 也能用。
 *
 * 回调统一切回主线程，Activity 里直接改控件即可。
 */
class AiClient(
    /**
     * 把回调切到主线程的方式。默认用 Handler 发到主线程；
     * 单元测试可以传 `{ it.run() }` 直接同步执行 —— 这样 SSE 解析能在 JVM 里被验证，
     * 不用整台模拟器。
     */
    private val dispatcher: ((Runnable) -> Unit)? = null
) {

    interface Listener {
        fun onDelta(text: String)
        fun onDone(full: String)
        fun onError(message: String)
    }

    private companion object {
        const val CONNECT_TIMEOUT = 15_000
        const val READ_TIMEOUT = 120_000
    }

    private val post: (Runnable) -> Unit =
        dispatcher ?: { r -> Handler(Looper.getMainLooper()).post(r) }

    private var conn: HttpURLConnection? = null

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
        runCatching { conn?.disconnect() }
    }

    fun chat(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: JSONArray,
        listener: Listener
    ) {
        cancelled = false
        val url = baseUrl.trim().trimEnd('/') + "/chat/completions"
        Thread {
            val sb = StringBuilder()
            try {
                var withThinking = true
                var c = open(url, apiKey, model, messages, withThinking)
                conn = c
                var code = c.responseCode
                if (code == 400 && withThinking) {
                    val raw = readAll(c)
                    val low = raw.lowercase()
                    if (low.contains("thinking") || low.contains("unknown") || low.contains("invalid")) {
                        runCatching { c.disconnect() }
                        withThinking = false
                        c = open(url, apiKey, model, messages, withThinking)
                        conn = c
                        code = c.responseCode
                    } else {
                        if (!cancelled) post { listener.onError(explain(code, raw)) }
                        return@Thread
                    }
                }

                if (code !in 200..299) {
                    val raw = readAll(c)
                    if (!cancelled) post { listener.onError(explain(code, raw)) }
                    return@Thread
                }

                BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (cancelled) break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload.isEmpty()) continue
                        if (payload == "[DONE]") break
                        val delta = runCatching {
                            JSONObject(payload)
                                .optJSONArray("choices")?.optJSONObject(0)
                                ?.optJSONObject("delta")?.optString("content").orEmpty()
                        }.getOrDefault("")
                        if (delta.isNotEmpty()) {
                            sb.append(delta)
                            val chunk = delta
                            post { if (!cancelled) listener.onDelta(chunk) }
                        }
                    }
                }

                if (!cancelled) {
                    val full = sb.toString()
                    if (full.isBlank()) {
                        post { listener.onError("模型这次没吐字。可能是模型名不对，或者被限流了。") }
                    } else {
                        post { listener.onDone(full) }
                    }
                }
            } catch (e: Exception) {
                if (!cancelled) post { listener.onError(explainException(e)) }
            } finally {
                runCatching { conn?.disconnect() }
                conn = null
            }
        }.apply { isDaemon = true }.start()
    }

    private fun open(
        url: String,
        apiKey: String,
        model: String,
        messages: JSONArray,
        withThinking: Boolean
    ): HttpURLConnection {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "text/event-stream")
        }
        val body = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            put("stream", true)
            put("temperature", 0.7)
            put("max_tokens", 2048)
            if (withThinking) {
                put("thinking", JSONObject().put("type", "disabled"))
            }
        }.toString()
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return c
    }

    private fun readAll(c: HttpURLConnection): String = runCatching {
        (c.errorStream ?: c.inputStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
    }.getOrNull().orEmpty()

    /** 把 HTTP 状态码翻译成「人话 + 下一步做什么」 */
    private fun explain(code: Int, raw: String): String {
        val detail = extractApiMessage(raw)
        val head = when (code) {
            401, 403 -> "Key 不对或已失效（$code）。去服务商后台重新复制，注意别多带空格。"
            402 -> "余额不足（402）。DeepSeek 要先充值；想免费就切到智谱 GLM-4.7-Flash。"
            404 -> "地址或模型名不对（404）。检查 Base URL（到 /v4 这一级）和模型名。"
            422 -> "参数不被接受（422）。多半是模型名写错了。"
            429 -> "请求太频繁或额度用完（429）。等一会儿再试。"
            in 500..599 -> "服务商那边出错（$code），不是你填错。稍后再试。"
            else -> "请求失败（$code）。"
        }
        return if (detail.isBlank()) head else "$head\n\n服务商原话：$detail"
    }

    private fun explainException(e: Exception): String {
        val m = (e.message ?: "").lowercase()
        return when {
            m.contains("timeout") || m.contains("timed out") ->
                "等太久没回应。可能网络慢，或者服务商在排队；再试一次。"
            m.contains("unable to resolve host") || m.contains("unknownhost") ->
                "连不上服务商。检查网络，或 Base URL 是否写错。"
            m.contains("ssl") || m.contains("certificate") ->
                "证书问题，换成官方地址试试。"
            else -> "请求出错：" + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** 各家错误字段：{"error":{"message":…}} 或 {"message":…} */
    private fun extractApiMessage(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching {
            val o = JSONObject(raw)
            o.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: o.optString("message").takeIf { it.isNotBlank() }
                ?: raw.take(200)
        }.getOrDefault(raw.take(200))
    }
}
