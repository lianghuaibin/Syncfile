# 增量扫描 + 历史文件夹同步确认 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 同步扫描只处理上次扫描之后修改过的文件(可手动全量),点历史文件夹先弹确认框再上传。

**Architecture:** 全部改动在 Android 客户端。`UploadService` 扫描时用 `DocumentFile.lastModified()` 对 cutoff 过滤,cutoff 按 `uri|server|target` 组合存在 SharedPreferences;`MainActivity` 加一个"全量扫描"CheckBox 并把历史项点击改为确认对话框。协议与 server.py 不变。

**Tech Stack:** Kotlin, Android SAF (DocumentFile), SharedPreferences, AlertDialog (androidx.appcompat)。

## Global Constraints

- **不要执行任何 `git commit` / `git add`** —— 用户要求审查后再提交(设计文档已单独提交,代码一律不提交)。
- 无测试设施,每个任务的验证 = `./gradlew :app:compileDebugKotlin` 编译通过 + 计划中列出的手工验证步骤。
- 注释、日志、UI 文案用中文,风格与现有代码一致。
- 不改动 `UploadClient.kt` 与 `server.py`(协议不变)。

---

### Task 1: strings.xml 新增文案

**Files:**
- Modify: `app/src/main/res/values/strings.xml`

**Interfaces:**
- Produces: `full_scan_label`、`history_title`(改文案)、`confirm_sync_title`、`confirm_sync_message` 字符串资源,供 Task 2/3/4 引用。

- [ ] **Step 1: 添加字符串资源**

在 `strings.xml` 的 `<string name="not_selected">` 之后添加:

```xml
    <string name="full_scan_label">全量扫描（忽略上次扫描时间）</string>
    <string name="confirm_sync_title">开始同步？</string>
    <string name="confirm_sync_message">📁 %1$s → %2$s\n目标目录: %3$s</string>
```

- [ ] **Step 2: 修改历史标题文案**(原来是"点击直接上传",现在有确认框了)

把 `strings.xml` 第 8 行:

```xml
    <string name="history_title">同步历史（点击直接上传）</string>
```

改为:

```xml
    <string name="history_title">同步历史（点击后确认上传）</string>
```

- [ ] **Step 3: 验证编译**

Run: `cd /Users/chaos/developer/github/Syncfile && ./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

---

### Task 2: 布局加"全量扫描"CheckBox

**Files:**
- Modify: `app/src/main/res/layout/activity_main.xml:63-71`

**Interfaces:**
- Produces: `@+id/checkFullScan`(CheckBox),供 Task 4 的 MainActivity 引用。

- [ ] **Step 1: 在 etTarget 与 btnSync 之间插入 CheckBox**

在 `activity_main.xml` 的 `etTarget` EditText(第 63-70 行)之后、`btnSync` Button(第 72 行)之前插入:

```xml
        <CheckBox
            android:id="@+id/checkFullScan"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="8dp"
            android:text="@string/full_scan_label" />
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

---

### Task 3: UploadService 增量扫描

**Files:**
- Modify: `app/src/main/java/com/syncfile/app/UploadService.kt`

**Interfaces:**
- Consumes: 现有 `SyncState.log()`、`SyncState.start()`。
- Produces:
  - `UploadService.start()` 新增参数 `fullScan: Boolean = false`(Task 4 调用时传入);
  - Intent extra `EXTRA_FULL_SCAN = "full_scan"`;
  - prefs key `KEY_LAST_SCAN = "last_scan"`(存 JSON:组合键 -> 毫秒时间戳)。

- [ ] **Step 1: companion object 增加 extra、prefs key 与 last-scan 读写辅助**

在 `UploadService.kt` 的 companion object(第 252 行起)中,`const val ACTION_STOP = "stop"` 之后加:

```kotlin
        const val EXTRA_FULL_SCAN = "full_scan"
        private const val KEY_LAST_SCAN = "last_scan"
```

并在 companion object 内(`start()` 之前)加两个静态辅助:

```kotlin
        /** 组合键:换服务器/目标目录后没有历史时间,自动退回全量扫描 */
        private fun lastScanKey(uri: Uri, server: String, target: String): String =
            "$uri|$server|$target"

        /** 读取上次扫描时间;没有记录返回 0(全量) */
        private fun readLastScan(context: Context, uri: Uri, server: String, target: String): Long {
            val obj = JSONObject(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_LAST_SCAN, "{}") ?: "{}"
            )
            return obj.optLong(lastScanKey(uri, server, target), 0L)
        }

        /** 目录收集完成后写入本次扫描时间 */
        private fun writeLastScan(context: Context, uri: Uri, server: String, target: String, time: Long) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val obj = JSONObject(prefs.getString(KEY_LAST_SCAN, "{}") ?: "{}")
            obj.put(lastScanKey(uri, server, target), time)
            prefs.edit().putString(KEY_LAST_SCAN, obj.toString()).apply()
        }
```

同时把 companion object 里现有的 `private const val CHANNEL_ID = "sync"` 之前加一行:

```kotlin
        private const val PREFS = "syncfile"
```

(注意:MainActivity 里也有一份 `PREFS = "syncfile"`,两处字符串必须保持一致。)

companion object 顶部 import 区新增:

```kotlin
import org.json.JSONObject
```

- [ ] **Step 2: `start()` 增加 fullScan 参数并放入 Intent**

把现有 `start()`(第 266-273 行)改为:

```kotlin
        fun start(
            context: Context, uri: Uri, server: String, token: String?,
            target: String? = null, fullScan: Boolean = false
        ) {
            val intent = Intent(context, UploadService::class.java)
                .putExtra(EXTRA_URI, uri.toString())
                .putExtra(EXTRA_SERVER, server)
                .putExtra(EXTRA_TOKEN, token)
                .putExtra(EXTRA_TARGET, target)
                .putExtra(EXTRA_FULL_SCAN, fullScan)
            context.startForegroundService(intent)
        }
```

- [ ] **Step 3: `onStartCommand` 读取 extra,保存 server 供 last-scan 组合键用**

把字段声明区(第 41-44 行)改为:

```kotlin
    private lateinit var treeUri: Uri
    private lateinit var client: UploadClient
    /** 服务器上的目标子目录,空字符串表示保存到服务器根目录 */
    private lateinit var targetDir: String
    private lateinit var serverUrl: String
    private var fullScan: Boolean = false
```

`onStartCommand` 中,`targetDir = normalizeTarget(...)` 之后、`treeUri = ...` 之前加:

```kotlin
        serverUrl = server
        fullScan = intent?.getBooleanExtra(EXTRA_FULL_SCAN, false) ?: false
```

- [ ] **Step 4: `runSync()` 计算 cutoff、扫描后写 last_scan、调整日志**

把 `runSync()` 开头部分(第 80-100 行)改为:

```kotlin
    private suspend fun runSync() {
        try {
            val root = DocumentFile.fromTreeUri(this, treeUri)
            if (root == null || !root.canRead()) {
                SyncState.log("错误:无法读取所选文件夹,请重新选择")
                finish("失败")
                return
            }

            val cutoff = if (fullScan) 0L else readLastScan(this, treeUri, serverUrl, targetDir)
            val scanStart = System.currentTimeMillis()
            if (cutoff > 0) {
                val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
                SyncState.log("增量扫描:仅查找 ${fmt.format(cutoff)} 之后修改的文件")
            } else {
                SyncState.log("全量扫描")
            }

            SyncState.log("正在扫描文件列表…")
            val files = ArrayList<Pair<DocumentFile, String>>() // (文件, 相对路径)
            collectFiles(root, "", files, cutoff)
            // 收集完成后才更新时间:本次同步期间新改的文件(mtime > cutoff)下次仍会被扫到
            writeLastScan(this, treeUri, serverUrl, targetDir, scanStart)
            if (files.isEmpty()) {
                SyncState.log(
                    if (cutoff > 0) "没有新增或修改的文件,无事可做" else "所选文件夹为空,无事可做"
                )
                finish("完成")
                return
            }
```

后面的 `rootName` / `prefix` / 上传循环部分保持不变。

- [ ] **Step 5: `collectFiles` 增加 cutoff 参数**

把第 195-206 行的 `collectFiles` 改为:

```kotlin
    /** cutoff > 0 时只收集该时间之后修改的文件;拿不到修改时间(lastModified<=0)的文件兜底收集 */
    private fun collectFiles(
        dir: DocumentFile, prefix: String, cutoff: Long,
        out: MutableList<Pair<DocumentFile, String>>
    ) {
        for (child in dir.listFiles()) {
            if (cancelled.get()) return
            val name = child.name ?: continue
            val path = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                collectFiles(child, path, cutoff, out)
            } else {
                if (cutoff <= 0 || child.lastModified() > cutoff) {
                    out.add(child to path)
                }
            }
        }
    }
```

- [ ] **Step 6: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

---

### Task 4: MainActivity 接 CheckBox + 历史点击确认框

**Files:**
- Modify: `app/src/main/java/com/syncfile/app/MainActivity.kt`

**Interfaces:**
- Consumes: `UploadService.start(context, uri, server, token, target, fullScan)`(Task 3)、`R.id.checkFullScan`(Task 2)、`R.string.confirm_sync_title` / `confirm_sync_message`(Task 1)。

- [ ] **Step 1: onCreate 绑定 CheckBox,点同步时读取状态传给 Service**

字段声明区(第 37 行 `etTarget` 之后)加:

```kotlin
    private lateinit var checkFullScan: android.widget.CheckBox
```

`onCreate` 中 `etTarget = findViewById(...)` 之后加:

```kotlin
        checkFullScan = findViewById(R.id.checkFullScan)
```

`onSyncClicked()` 末尾的 `UploadService.start(...)` 调用(第 126 行)改为:

```kotlin
        UploadService.start(
            this, uri, server, etToken.text.toString().trim(),
            etTarget.text.toString().trim(), checkFullScan.isChecked
        )
```

- [ ] **Step 2: 历史项点击改为确认对话框**

`renderHistory()` 中 `setOnClickListener`(第 225-228 行)由直接开始改为弹框:

```kotlin
                setOnClickListener { confirmSync(uri, name) }
```

并在 `selectFolder()`(第 239 行)之前新增方法:

```kotlin
    /** 点历史文件夹后先确认,再选中并开始上传 */
    private fun confirmSync(uri: Uri, name: String) {
        val server = etServer.text.toString().trim()
        // etTarget 为空时 Service 端会保存到服务器根目录,确认框里如实提示
        val target = etTarget.text.toString().trim().ifEmpty { "(服务器根目录)" }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.confirm_sync_title)
            .setMessage(getString(R.string.confirm_sync_message, name, server, target))
            .setPositiveButton(R.string.start_sync) { _, _ ->
                selectFolder(uri)
                onSyncClicked()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
```

- [ ] **Step 3: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 构建 APK 确认资源无误**

Run: `./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL

---

### Task 5: 手工验证清单(交给用户)

代码无法自动验证 SAF 行为与 UI 交互,以下是给用户的手工验证清单:

- [ ] 首次同步某文件夹:日志显示「全量扫描」,全部上传。
- [ ] 再次同步同一文件夹(不改服务器/目标目录):日志显示「增量扫描:仅查找 …」,没有改动时提示「没有新增或修改的文件」。
- [ ] 在文件夹里新增/修改一个文件后再同步:只有该文件被上传。
- [ ] 勾选「全量扫描」再同步:日志显示「全量扫描」并重新走一遍(服务器端已一致的会被 /check 跳过)。
- [ ] 换一个服务器地址(或目标目录)再同步:即使没勾全量,也执行全量扫描(组合键失效导致)。
- [ ] 点历史文件夹:弹出确认框,显示文件夹名、服务器、目标目录;取消则不开始,确认才上传。
- [ ] 点「开始同步」按钮:行为与之前一致,直接开始。
- [ ] 移入一个修改时间为很久以前的旧文件:增量扫描不会上传它(已知局限),勾选全量扫描后会上传。
- [ ] 同步中途点「停止」,再同步一次:日志应显示同一个增量 cutoff 时间(取消不推进)。
- [ ] 同步中途断开服务器制造失败:下次同步仍按旧 cutoff 全量重扫,失败的文件被重传。
- [ ] 同步运行中点历史文件夹:应提示「正在同步中」而不是弹确认框。
- [ ] 服务器地址带不带末尾斜杠各填一次:第二次会退回全量扫描(组合键不同),属预期。
