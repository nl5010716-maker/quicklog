package com.sea.quicklog

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AI 接口这段最容易悄悄坏（SSE 逐行解析、[DONE]、错误码翻译、
 * thinking 字段被拒后重试），而这台机器没有模拟器 —— 所以用一个手写的
 * 最小 HTTP 假服务器在 JVM 里把它跑通。
 *
 * 为什么不用 com.sun.net.httpserver：Android 单元测试的编译 classpath 里没有它。
 */
class AiClientTest {

    /** 极简 HTTP/1.1 服务端：读一个请求，回一段固定内容，然后断开 */
    private class FakeServer(val responder: (index: Int, body: String) -> Pair<Int, String>) {
        private val socket = ServerSocket(0)
        val port: Int get() = socket.localPort
        val bodies: MutableList<String> = Collections.synchronizedList(ArrayList())
        val paths: MutableList<String> = Collections.synchronizedList(ArrayList())
        private val worker = Thread { loop() }.apply { isDaemon = true; start() }

        private fun loop() {
            while (!socket.isClosed) {
                val s = try {
                    socket.accept()
                } catch (e: Exception) {
                    return
                }
                try {
                    handle(s)
                } catch (e: Exception) {
                    // 测试里不关心单个连接出错
                } finally {
                    runCatching { s.close() }
                }
            }
        }

        private fun handle(s: Socket) {
            val input = BufferedInputStream(s.getInputStream())
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val c = input.read()
                if (c < 0) return
                head.append(c.toChar())
            }
            val lines = head.split("\r\n")
            val path = lines.first().split(" ").getOrElse(1) { "/" }
            val len = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            val buf = ByteArray(len)
            var read = 0
            while (read < len) {
                val n = input.read(buf, read, len - read)
                if (n < 0) break
                read += n
            }
            val body = String(buf, 0, read, Charsets.UTF_8)

            val index = synchronized(bodies) {
                bodies.add(body)
                paths.add(path)
                bodies.size - 1
            }
            val (code, text) = responder(index, body)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = s.getOutputStream()
            out.write(
                ("HTTP/1.1 $code OK\r\n" +
                    "Content-Type: text/event-stream; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
            )
            out.write(bytes)
            out.flush()
        }

        fun stop() = runCatching { socket.close() }.let { }
    }

    private var server: FakeServer? = null

    @After
    fun tearDown() {
        server?.stop()
        server = null
    }

    private fun route(responder: (index: Int, body: String) -> Pair<Int, String>): FakeServer =
        FakeServer(responder).also { server = it }

    private fun sse(vararg chunks: String): String = buildString {
        for (c in chunks) {
            val obj = JSONObject().put(
                "choices",
                JSONArray().put(JSONObject().put("delta", JSONObject().put("content", c)))
            )
            append("data: ").append(obj).append("\n\n")
        }
        append("data: [DONE]\n\n")
    }

    private fun run(
        srv: FakeServer,
        onDone: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ): List<String> {
        val deltas = Collections.synchronizedList(ArrayList<String>())
        val latch = CountDownLatch(1)
        AiClient { it.run() }.chat(
            baseUrl = "http://127.0.0.1:${srv.port}",
            apiKey = "test-key",
            model = "glm-4.7-flash",
            messages = JSONArray().put(
                JSONObject().put("role", "user").put("content", "你好")),
            listener = object : AiClient.Listener {
                override fun onDelta(text: String) {
                    deltas.add(text)
                }

                override fun onDone(full: String) {
                    onDone(full)
                    latch.countDown()
                }

                override fun onError(message: String) {
                    onError(message)
                    latch.countDown()
                }
            }
        )
        assertTrue("回调没回来（可能卡在读取）", latch.await(10, TimeUnit.SECONDS))
        return deltas
    }

    @Test
    fun `流式分片按顺序拼接`() {
        val s = route { _, _ -> 200 to sse("今天", "写了", "两件事") }
        val deltas = run(s)
        assertEquals(listOf("今天", "写了", "两件事"), deltas)
    }

    @Test
    fun `请求体带着 stream 和关闭的思考模式`() {
        val s = route { _, _ -> 200 to sse("ok") }
        run(s)
        val b = JSONObject(s.bodies.first())
        assertTrue(b.getBoolean("stream"))
        assertEquals("glm-4.7-flash", b.getString("model"))
        assertEquals("disabled", b.getJSONObject("thinking").getString("type"))
        assertEquals("/chat/completions", s.paths.first())
    }

    @Test
    fun `不认识 thinking 的接口会自动去掉字段重发`() {
        val s = route { i, _ ->
            if (i == 0) 400 to """{"error":{"message":"unknown field thinking"}}"""
            else 200 to sse("重试成功")
        }
        var done = ""
        val deltas = run(s, onDone = { done = it })
        assertEquals(2, s.bodies.size)
        assertTrue(JSONObject(s.bodies[1]).optJSONObject("thinking") == null)
        assertEquals("重试成功", done)
        assertEquals(listOf("重试成功"), deltas)
    }

    @Test
    fun `401 翻译成人话并附上服务商原话`() {
        val s = route { _, _ -> 401 to """{"error":{"message":"invalid api key"}}""" }
        var err = ""
        run(s, onError = { err = it })
        assertTrue(err.contains("Key 不对"))
        assertTrue(err.contains("invalid api key"))
    }

    @Test
    fun `402 提示余额不足并给出免费替代`() {
        val s = route { _, _ -> 402 to """{"message":"insufficient balance"}""" }
        var err = ""
        run(s, onError = { err = it })
        assertTrue(err.contains("余额不足"))
        assertTrue(err.contains("智谱"))
    }

    @Test
    fun `空回复算错误 不留空白气泡`() {
        val s = route { _, _ -> 200 to "data: [DONE]\n\n" }
        var err = ""
        run(s, onError = { err = it })
        assertTrue(err.contains("没吐字"))
    }
}
