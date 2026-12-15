# 同步前服务器连通性探测 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 同步开始前先用 3 秒超时探测服务器连通性,不通或令牌错误则立即失败,不再走扫描流程。

**Architecture:** 客户端-only。`UploadClient` 把 check 请求的公共部分抽成私有方法,新增 `ping()`(复用 `POST /check`、探针路径 `.syncfile-ping`、连接超时 3 秒,对旧版 server.py 兼容);`UploadService.runSync()` 开头调用 `ping()`,失败则记日志并 `finish("失败")`。不改 server.py、不改 UI。

**Tech Stack:** Kotlin,HttpURLConnection。

## Global Constraints

- **不要执行任何 `git commit` / `git add`** —— 用户要求审查后再提交。
- 无测试设施,验证 = `./gradlew :app:compileDebugKotlin` + `:app:assembleDebug` 编译通过(必须用 Java 21:`export JAVA_HOME=/opt/homebrew/Cellar/openjdk@21/21.0.10/libexec/openjdk.jdk/Contents/Home`)+ 手工验证。
- 注释、日志用中文,全角标点,与现有代码风格一致。
- 不改动 `server.py` 与 UI;协议无新增接口。

---

### Task 1: UploadClient.ping() + runSync 开头探测

**Files:**
- Modify: `app/src/main/java/com/syncfile/app/UploadClient.kt`
- Modify: `app/src/main/java/com/syncfile/app/UploadService.kt`(runSync 开头)

**Interfaces:**
- Consumes: 现有 `UploadClient.CheckResult`、`UploadService.runSync()` 的 `SyncState.log()` / `finish()` / 字段 `serverUrl`(上个功能已引入)。
- Produces: `UploadClient.ping(): CheckResult`(抛 `IOException`,401 时 message 为「令牌错误,请检查访问令牌」)。

- [ ] **Step 1: UploadClient 抽公共 postJson 并新增 ping()**

在 `UploadClient.kt` 中,把现有 `check()` 里"发 body、读响应"的部分抽成私有方法,并加常量与 `ping()`。companion object 改为:

```kotlin
    companion object {
        private const val TAG = "UploadClient"
        /** 普通请求的连接超时(毫秒) */
        private const val CONNECT_TIMEOUT = 10_000
        /** 探测服务器连通性的连接超时(毫秒),快速失败 */
        private const val PING_TIMEOUT = 3_000
        /** 探测用的 /check 路径,服务器上不会存在该文件,返回 exists=false 即代表可达 */
        private const val PROBE_PATH = ".syncfile-ping"
    }
```

`check()` 改为构建 body 后调用公共方法:

```kotlin
    /** 查询服务器上是否已存在该文件(大小、修改时间一致视为已存在) */
    @Throws(IOException::class)
    fun check(relPath: String, size: Long, mtime: Long): CheckResult {
        val body = JSONObject().put("path", relPath).put("size", size).put("mtime", mtime)
        return postCheck(body, CONNECT_TIMEOUT)
    }

    /** 探测服务器是否连通(复用 /check,旧版服务器无需升级;3 秒连接超时快速失败) */
    @Throws(IOException::class)
    fun ping(): CheckResult {
        val body = JSONObject().put("path", PROBE_PATH).put("size", 0).put("mtime", 0)
        return postCheck(body, PING_TIMEOUT)
    }

    /** 发送 /check 请求并解析响应;401 视为令牌错误 */
    @Throws(IOException::class)
    private fun postCheck(body: JSONObject, connectTimeoutMs: Int): CheckResult {
        val conn = open("/check")
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(body.toString().toByteArray(Charsets.UTF_8).size)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code == 401) throw IOException("令牌错误,请检查访问令牌")
            if (code != 200) throw IOException("check 失败: HTTP $code ${readError(conn)}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val obj = JSONObject(text)
            return CheckResult(obj.optBoolean("exists"), obj.optLong("size"), obj.optLong("mtime"))
        } finally {
            conn.disconnect()
        }
    }
```

(`open()` 保持不变,连接超时由 `postCheck` 覆盖设置。)

- [ ] **Step 2: runSync() 开头加探测**

在 `UploadService.kt` 的 `runSync()` 中,`val root = DocumentFile.fromTreeUri(...)` 之前插入:

```kotlin
            // 先探测服务器,不通就快速失败,避免白扫一遍
            SyncState.log("正在检测服务器…")
            try {
                client.ping()
            } catch (e: Exception) {
                SyncState.log("错误:无法连接服务器 $serverUrl,请检查地址、网络或令牌(${e.message})")
                finish("失败")
                return
            }
```

- [ ] **Step 3: 编译验证**

```bash
export JAVA_HOME=/opt/homebrew/Cellar/openjdk@21/21.0.10/libexec/openjdk.jdk/Contents/Home
./gradlew :app:compileDebugKotlin && ./gradlew :app:assembleDebug
```
Expected: 两条均 BUILD SUCCESSFUL

---

### Task 2: 手工验证清单(交给用户)

- [ ] 正常同步一次:日志依次出现「正在检测服务器…」→ 增量/全量扫描,流程与之前一致。
- [ ] 填一个不存在的服务器地址(如 http://192.0.2.1:8000)再同步:约 3 秒内日志显示「错误:无法连接服务器 …」,不出现「正在扫描文件列表…」。
- [ ] 启动 server.py 时带 `--token`,手机令牌故意填错:日志提示含「令牌错误」,不开始扫描。
- [ ] 填错令牌后改正再同步:正常上传(确认探测失败不影响后续)。
- [ ] 探测失败的同步之后,再次同步:仍按原 cutoff 增量扫描(失败不推进 last_scan)。
