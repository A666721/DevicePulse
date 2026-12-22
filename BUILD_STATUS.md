# DevicePulse v1.0.28 修复与验证记录

## 本轮修复
- 真机确认 GPU 采样链路问题：K80 / Android 17 在 `tracing_on=0` 时打开 `trace_pipe` 会立即 EOF，旧代码随后判定 `alive=0` 并跳过 AWK，导致 GPU 缓存长期不更新。现已改为先写 `tracing_on=1` 再启动读取，且不再以读取进程 0.9 秒后必须存活作为统计前提。
- GPU 守护取得锁后清理全局回退路径中旧守护遗留的非零 `tracing_on` / `gpu_work_period` enable 状态并记录 `tracefs-global-reset`，避免覆盖升级后停在跳过分支。
- 主界面页脚与两个弹窗版本号改为从已安装包 `versionName` 动态读取，修复升级后仍显示旧版 `v1.0.25` 的问题。
- FPS 采样前启用 TimeStats、退出时关闭；GPU 协议 19，版本更新为 `1.0.28`（versionCode 31）。

## 验证结果
- `:app:testDebugUnitTest`：10/10 通过。
- `:app:lintDebug`：0 error / 38 warning。
- `:app:assembleRelease`：成功，旧发布证书签名，覆盖安装成功。
- Shell 脚本 `sh -n` / `dash -n`：通过。
- 真机 v1.0.27 验证：守护版本 17/19，原神运行期间 GPU 从 8.0% → 36.7% → 21.1% 实时变化，FPS 60；强制停止后守护全部退出、锁删除、`tracing_on=0`、事件 enable=0；重新启动后 FPS/GPU 缓存正常恢复。
- 真机 v1.0.28 待覆盖安装确认页脚显示 `v1.0.28`。

## 产物
- APK：`app/build/outputs/apk/release/app-release.apk`，约 753 KB。