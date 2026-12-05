package com.roulete.chastity

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

internal class SiwcLoopback : Closeable {
    private val callbackPath = "/auth/callback"
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val redirectUri = "http://127.0.0.1:${server.localPort}$callbackPath"

    data class Callback(val code: String?, val clientId: String?, val error: String?)

    suspend fun await(state: String): Callback {
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(4)
        server.soTimeout = 1_000
        while (System.nanoTime() < deadline) {
            currentCoroutineContext().ensureActive()
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            }
            socket.use {
                val callback = readCallback(socket, state)
                val status = if (callback == null) "400 Bad Request" else "200 OK"
                val message = when {
                    callback == null -> "无效的授权回调。"
                    callback.error != null -> "授权未完成，请返回 Project Beta。"
                    else -> "已收到 ChatGPT 授权，请返回 Project Beta 完成登录。"
                }
                respond(socket, status, message)
                if (callback != null) return callback
            }
        }
        throw IllegalStateException("等待 ChatGPT 授权超时，请返回设置后重试。")
    }

    private fun readCallback(socket: Socket, state: String): Callback? {
        socket.soTimeout = 2_000
        val request = try {
            val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val line = reader.readLine() ?: return null
            while (!reader.readLine().isNullOrEmpty()) {
                // Read through the headers so the browser can receive the reply.
            }
            line.split(' ', limit = 3)
        } catch (_: IOException) {
            return null
        }
        if (request.size != 3 || request[0] != "GET") return null
        val uri = runCatching { URI(request[1]) }.getOrNull() ?: return null
        if (uri.isAbsolute || uri.rawAuthority != null || uri.rawPath != callbackPath) return null
        val fields = uri.rawQuery.orEmpty().split('&').associate { pair ->
            pair.substringBefore('=') to URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
        }
        if (fields["state"] != state) return null
        val error = fields["error"]?.takeIf { it.isNotBlank() }
        val code = fields["code"]?.takeIf { it.isNotBlank() }
        if (code == null && error == null) return null
        return Callback(code, fields["client_id"], error)
    }

    private fun respond(socket: Socket, status: String, message: String) {
        val body = message.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        try {
            socket.getOutputStream().apply {
                write(headers.toByteArray(Charsets.US_ASCII))
                write(body)
                flush()
            }
        } catch (_: IOException) {
            // The browser may close the tab after it sends the callback.
        }
    }

    override fun close() = server.close()
}
