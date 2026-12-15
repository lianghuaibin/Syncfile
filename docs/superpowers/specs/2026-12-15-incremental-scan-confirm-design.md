# 设计:增量扫描 + 历史文件夹同步确认

日期:2026-12-15

## 背景

Syncfile 当前每次同步都会全量递归遍历所选文件夹,并对每个文件发一次 `/check` 请求,文件夹大时很慢。另外点历史文件夹会立即开始上传,容易误触。

## 功能 1:基于上次扫描时间的增量扫描

### 方案

采用**客户端本地过滤**:扫描时用 `DocumentFile.lastModified()` 与上次扫描时间比较,只有新改动的文件进入上传列表。不改动协议、不改动 server.py。省掉的是大量 `/check` 网络往返;目录仍会全部遍历(SAF 目录修改时间不可靠,不作为剪枝依据)。

### 细节

1. **存储**:SharedPreferences 新增 key,按 `uri|server|target` 组合存 `last_scan_time`(毫秒)。
   - 用组合键的原因:换服务器或目标目录时没有历史时间,自动退回全量扫描,避免"增量认为没新文件导致什么都不传"。
2. **过滤规则**(`UploadService.collectFiles` 增加 `cutoff` 参数):
   - `lastModified() > cutoff` → 收集;
   - `lastModified() <= 0`(SAF 拿不到时间)→ 兜底收集(由现有 `/check` 比对跳过已一致的文件);
   - 目录:一律递归。
3. **时间更新时机**:扫描开始前记 `scanStart = System.currentTimeMillis()`,同步**完整跑完(未取消且无失败)**后才写入 prefs,写入的值为 `scanStart - 5 秒`(余量)。理由:
   - 取消或有失败时不推进,下次仍从旧 cutoff 重扫;已上传成功的文件由 `/check` 比对跳过,不会重复上传;
   - 本次同步期间新改的文件 mtime > scanStart,下次仍会被扫到;
   - SAF/SD 卡的修改时间精度可能截断到秒,系统时钟也可能回拨,留 5 秒余量,代价只是下次多几次 `/check`;
   - `files.isEmpty()` 分支(未取消)同样按此规则写入。
4. **全量开关**:`etTarget` 与"开始同步"按钮之间加 CheckBox「全量扫描(忽略上次扫描时间)」,默认不勾。勾选时 `cutoff = 0`,但 `last_scan_time` 仍照常更新。通过 Intent extra 传给 `UploadService`。
5. **日志**:
   - 增量:「增量扫描:仅查找 <格式化时间> 之后修改的文件」;
   - 全量:「全量扫描」;
   - 增量扫到 0 个文件:「没有新增或修改的文件」。

### 涉及文件

- `app/src/main/java/com/syncfile/app/UploadService.kt`:cutoff 参数、读写 last_scan_time、日志。
- `app/src/main/java/com/syncfile/app/MainActivity.kt`:读取 CheckBox 状态,传入 extra。
- `app/src/main/res/layout/activity_main.xml`:CheckBox。
- `app/src/main/res/values/strings.xml`:文案。

## 功能 2:点历史文件夹先确认

`MainActivity.renderHistory()` 中历史项点击后不再直接 `onSyncClicked()`,改为弹 `AlertDialog`:

- 标题:「开始同步?」
- 内容:📁 文件夹名 → 服务器地址、目标目录(取当前 `etServer` / `etTarget` 输入框的值);
- 「开始同步」→ 执行原有 `selectFolder()` + `onSyncClicked()`;
- 「取消」→ 不做任何事;
- 「开始同步」按钮行为不变(仍直接执行)。

### 涉及文件

- `app/src/main/java/com/syncfile/app/MainActivity.kt`
- `app/src/main/res/values/strings.xml`

## 已知局限

通过移动、解压等方式进入目录且保留了旧修改时间的文件,其 mtime 不大于 cutoff,增量扫描不会收集它们,需要勾选「全量扫描」才会上传。界面日志不会提示此类文件。

## 测试

项目无既有测试设施,以手工验证为主:构建通过,并在真机/模拟器走一遍增量、全量、确认弹窗流程。
