package com.syncfile.app

import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 与接收服务器通信的 HTTP 客户端。
 *
 * 协议（与 server.py 对应）：
 *   POST /check   {"path","size","mtime"} -> {"exists":bool,"size":long,"mtime":long}
 *   POST /upload?path=..&mtime=..         body=原始文件字节 -> {"ok":true}
 * 令牌通过请求头 X-Token 携带（服务器未设置令牌时忽略）。
 */
class UploadClient(baseUrlIn: String, private val token: String?) {

    private val baseUrl: String = baseUrlIn.trim().trimEnd('/')

    class CheckResult(val exists: Boolean, val size: Long, val mtime: Long)

    private fun open(path: String): HttpURLConnection {
        val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT
        conn.readTimeout = READ_TIMEOUT
        if (!token.isNullOrBlank()) conn.setRequestProperty("X-Token", token)
        return conn
    }

    /** 查询服务器上是否已存在该文件（大小、修改时间一致视为已存在） */
    @Throws(IOException::class)
    fun check(relPath: String, size: Long, mtime: Long): CheckResult {
        val body = JSONObject().put("path", relPath).put("size", size).put("mtime", mtime)
        return postCheck(body, CONNECT_TIMEOUT)
    }

    /** 探测服务器是否连通（复用 /check，旧版服务器无需升级；3 秒连接超时、5 秒读超时，快速失败） */
    @Throws(IOException::class)
    fun ping(): CheckResult {
        val body = JSONObject().put("path", PROBE_PATH).put("size", 0).put("mtime", 0)
        return postCheck(body, PING_TIMEOUT, readTimeoutMs = PING_READ_TIMEOUT)
    }

    /** 发送 /check 请求并解析响应；401 视为令牌错误。连接、读取超时由调用方指定（覆盖 open() 的默认值） */
    @Throws(IOException::class)
    private fun postCheck(
        body: JSONObject, connectTimeoutMs: Int, readTimeoutMs: Int = READ_TIMEOUT
    ): CheckResult {
        val conn = open("/check")
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(body.toString().toByteArray(Charsets.UTF_8).size)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code == 401) throw IOException("令牌错误，请检查访问令牌")
            if (code != 200) throw IOException("check 失败: HTTP $code ${readError(conn)}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val obj = JSONObject(text)
            return CheckResult(obj.optBoolean("exists"), obj.optLong("size"), obj.optLong("mtime"))
        } finally {
            conn.disconnect()
        }
    }

    /** 流式上传文件内容（不在内存中缓存整个文件） */
    @Throws(IOException::class)
    fun upload(relPath: String, size: Long, mtime: Long, input: InputStream) {
        val enc = URLEncoder.encode(relPath, "UTF-8")
        val conn = open("/upload?path=$enc&mtime=$mtime")
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setFixedLengthStreamingMode(size)
            input.copyTo(conn.outputStream, DEFAULT_BUFFER_SIZE * 16)
            conn.outputStream.flush()
            val code = conn.responseCode
            if (code != 200) throw IOException("upload 失败: HTTP $code ${readError(conn)}")
        } finally {
            conn.disconnect()
        }
    }

    private fun readError(conn: HttpURLConnection): String = try {
        conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(200) ?: ""
    } catch (e: Exception) {
        ""
    }

    companion object {
        private const val TAG = "UploadClient"
        /** 普通请求的连接超时（毫秒） */
        private const val CONNECT_TIMEOUT = 10_000
        /** 普通请求的读超时（毫秒） */
        private const val READ_TIMEOUT = 60_000
        /** 探测服务器连通性的连接超时（毫秒），快速失败 */
        private const val PING_TIMEOUT = 3_000
        /** 探测服务器连通性的读超时（毫秒），避免服务器接受连接却不响应时长时间卡住 */
        private const val PING_READ_TIMEOUT = 5_000
        /** 探测用的 /check 路径，服务器上不会存在该文件，返回 exists=false 即代表可达 */
        private const val PROBE_PATH = ".syncfile-ping"
    }
}
