# 设计:同步前服务器连通性探测

日期:2026-12-15

## 背景

当前点「开始同步」后,UploadService 直接开始扫描整个文件夹,扫完才开始第一次 `/check` 请求。如果服务器地址填错、服务没启动或不在同一局域网,用户要等一段扫描时间后才看到失败。需求:同步开始前先探测服务器,不通则立即失败。

## 方案选择

采用**复用现有 `POST /check` 探测**,不改 server.py:

- 探针请求:`POST /check`,body `{"path":".syncfile-ping","size":0,"mtime":0}`。可达的服务器(含旧版本)返回 200 + `{"exists":false,...}`。
- 与加 `GET /ping` 相比:不要求服务器升级,已部署的旧 server.py 完全兼容。
- 令牌错误(401「令牌错误」)也会在探测阶段暴露,日志更明确。

## 细节

1. **`UploadClient.ping()`**:发送上述探针 check 请求,返回 `CheckResult`。探测专用连接超时 **3 秒**(普通请求仍 10 秒),实现快速失败。可达 → 正常返回;抛 `IOException` → 视为不连通。
2. **`UploadService.runSync()` 开头**(日志「正在检测服务器…」→ 探测,在扫描之前):
   - 成功 → 继续原有流程(读文件夹、增量扫描、上传);
   - 失败 → 日志「错误:无法连接服务器 <地址>,请检查地址、网络或令牌」;若响应为 401 则提示「令牌错误,请检查访问令牌」;`finish("失败")` 直接结束。
3. **不扫描、不上传、不推进 last_scan**:失败路径本来就不写 last_scan,下次同步仍按旧 cutoff 重扫。
4. **不改 server.py、不改 UI。**

### 涉及文件

- `app/src/main/java/com/syncfile/app/UploadClient.kt`:新增 `ping()`。
- `app/src/main/java/com/syncfile/app/UploadService.kt`:`runSync()` 开头探测与失败处理。

## 测试

项目无既有测试设施,以手工验证为主:构建通过,并验证服务器关停/地址填错时立即失败且日志明确;服务器正常时流程不受影响。
