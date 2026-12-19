# 手表进程管家（WatchProcManager）

> 一款为 Wear OS 智能手表打造的后台进程管理工具，借助 Shizuku / Whizuku 的 shell 权限，在手表上即可查看、清理、锁定应用，并统计耗电与运行时长。无需 Root、无需 Google 服务。

**核心能力**

- **查看后台进程** — 实时列出第三方应用进程、PID 与内存占用
- **一键清理后台** — 安全结束所有第三方后台进程，锁定的应用自动跳过
- **应用锁** — 锁定重要应用，清理时不被误杀
- **耗电 / 运行时长统计** — 按应用统计耗电、前后台时长与存活时间
- **结束 / 强制停止** — 按需关闭单个应用
- **表冠 / 表圈自定义** — 滚动模式、表冠振动、旋转方向、转动步进均可调
- **丝滑滑动返回** — 跟随手势的右滑返回动画，适配多机型
- **赞赏作者** — 关于页内置微信 / 支付宝赞赏码，支持点击放大

**下载安装**：[v2.10.0 APK 安装包](apk/watch-procmanager-v2.10.0.apk)（约 1 MB，点开后选「Raw / 下载」）

**适配机型**：三星 Galaxy Watch 4/5/6/7/Ultra、OPPO Watch 3/4 Pro、小米 Watch 5 / Watch 1（含国际版，S 系列不支持）
**技术栈**：Kotlin · Wear Compose · Shizuku API · Gradle 8.7
**开源协议**：MIT

一款为 **三星 Galaxy Watch 7（Wear OS）** 打造的后台进程管理应用，同样适用于
**OPPO Watch（Watch 3/4 系列）、小米手表（Watch 5 等）**。

它本身只申请最小权限，**真正的"杀进程"能力来自 ADB（shell）权限**——通过开源框架
[Shizuku](https://shizuku.rikka.app/zh/) 实现：手表上运行 Shizuku（或 Whizuku）服务，
本应用通过其授权获得 shell 身份来执行系统命令，权限等级与电脑上的 `adb shell` 完全一致。

> **关于 Shizuku / Whizuku**：应用采用官方 Shizuku API（`dev.rikka.shizuku`）+ Provider
> 机制对接，官方 Shizuku、Whizuku 及其他社区分支（Shizuku Next、Shizako 等）均实现了
> 同一套协议——**服务端用哪种、以哪种方式激活（无线调试 / 电脑 adb / Root / Dhizuku）
> 都与本应用无关，装好授权即可用，无需任何配置**。

## 机型兼容性

| 手表 | 系统 | 开发者选项入口 | 连接方式 |
|---|---|---|---|
| 三星 Galaxy Watch 4/5/6/7、Ultra | Wear OS（One UI Watch） | 设置 → 关于手表 → 软件信息 → 连点"软件版本"5 次 | 无线调试（Wi-Fi） |
| OPPO Watch 3 / 3 Pro / 4 Pro | Android 底层 ColorOS Watch | 设置 → 其他设置 → 关于手表 → 版本信息 → 连点"版本号"5 次 | USB（充电底座连电脑）或无线调试 |
| 小米手表 Watch 5 / Watch 1（含国际版，Wear OS 版本） | Wear OS | 设置 → 系统 → 关于 → 连点"版本号"7 次 | 无线调试（WLAN 调试） |

> ⚠️ 注意：OPPO Watch Free、一加手表等 **RTOS（非安卓）系统**的手表无法使用本应用；
> 小米 **S 系列不支持**（Vela/HyperOS 自研系统），仅 Watch 5、Watch 1 可用。
> 判断方法：设置里能找到"关于手表/版本号"并有"开发者模式"提示、支持 ADB 调试的，基本都是安卓底层，可用。
>
> 本应用不依赖 Google 服务、不依赖应用商店，APK 侧载即可安装。

## 功能

| 功能 | 命令 | 说明 |
|---|---|---|
| 查看后台第三方进程 | `ps -A` + `pm list packages -3` | 显示应用名、PID、内存占用 |
| 结束后台进程 | `am kill <包名>` | **安全**：只清后台缓存进程，不影响前台 |
| 强制停止应用 | `am force-stop <包名>` | 彻底：连前台、通知一起停 |
| 一键清理后台 | `am kill-all` | 等同系统"立即优化"，清理所有后台缓存进程 |
| 内存概况 | `/proc/meminfo` | 显示内存已用百分比和剩余量 |

## 目录结构

```
WatchProcManager/
├── app/                        # Wear OS 应用源码（Kotlin + Wear Compose）
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/watch/procmanager/
│       │   ├── MainActivity.kt     # 界面（表盘 UI）
│       │   ├── ShizukuHelper.kt    # Shizuku 连接与授权
│       │   └── ProcessManager.kt   # shell 命令执行与进程解析
│       └── res/
├── gradle/wrapper/             # Gradle Wrapper（8.7）
├── watch_manage.sh             # 纯 ADB 备选方案（不装 App 也能管理进程）
└── README.md
```

## 一、手表端打开开发者选项

- **三星 Galaxy Watch 7**：表盘下滑 → 设置 → 关于手表 → 软件信息 → 连点 **"软件版本" 5 次**
  （注意：是"软件版本"，不是"One UI 版本"）→ 返回设置最底部打开 **开发者选项** →
  开启 **ADB 调试** 和 **无线调试**
- **OPPO Watch 3 / 4 系列**：设置 → 其他设置 → 关于手表 → 版本信息 → 连点 **"版本号" 5 次** →
  返回"其他设置"进入 **开发者选项** → 勾选 **USB 调试**（部分固件也有"无线调试"，可一并开启）
- **小米 Watch 5**：设置 → 系统 → 关于 → 连点 **"版本号" 7 次** → 返回进入 **开发者选项** →
  开启 **ADB 调试** 和 **通过 WLAN 调试**

## 二、安装应用（三选一）

**前提：手表上已有 Shizuku 或 Whizuku，且服务已启动**（你已完成 ✅）。
应用首次打开时点"申请 Shizuku / Whizuku 权限"，在弹出的对话框里点允许即可——
授权一次长期有效。若曾选"拒绝且不再询问"，需到 Shizuku/Whizuku 应用内手动允许本应用。
若换新手表还没装服务端，从 https://shizuku.rikka.app/download/ 下载 APK 装到手表。

### 方式 A：电脑 adb 安装（通用，推荐）

1. 电脑安装 [adb（Android 平台工具）](https://developer.android.com/tools/releases/platform-tools)
2. 让电脑与手表建立 ADB 连接（任选其一）：
   - **无线调试**（三星/小米/支持无线的 OPPO）：手表上开"无线调试"→"配对新设备"，
     记下配对码、IP、端口，然后：
     ```bash
     adb pair <IP>:<配对端口>     # 输入手表上显示的 6 位配对码
     adb connect <IP>:<连接端口>
     ```
   - **USB 连接**（OPPO Watch 3/4：手表放入充电底座，数据线连电脑；上滑通知栏选"文件传输模式"）：
     直接 `adb devices` 确认设备出现，手表弹窗选"允许 USB 调试"并勾选"始终允许"
3. 安装本应用：
   ```bash
   adb install app-release.apk
   ```
   如遇到报错，可加 `-r -t` 参数：`adb install -r -t app-debug.apk`

### 方式 B：手机端工具安装（无需电脑）

手机上安装「腕间应用助手」「WearOS 工具箱」或「甲壳虫ADB助手」，把手表开发者选项里
显示的 ADB 地址和端口填进去连接，然后选择本应用的 APK 文件安装即可。

### 方式 C：OPPO 手表用「安卓手表 ADB 工具箱」（OPPO 用户常用）

电脑安装工具箱 → USB 连接手表 → "安装应用" → 选择自定义 APK 安装。

## 三、编译打包

在 Android Studio（或命令行）中打开本项目：

```bash
./gradlew :app:assembleRelease     # 产物在 app/build/outputs/apk/release/
./gradlew :app:assembleDebug       # 调试包（无需签名配置）
```

> Debug 包可直接 adb install；Release 包默认用 debug 签名，未配置正式签名密钥。

## 四、每次使用（手表端，无需电脑）

1. 启动手表上的 Shizuku / Whizuku 服务（用你习惯的任何方式激活）
2. 打开 **手表进程管家** → 服务运行中会自动识别；未授权时点"申请权限"并允许
3. "查看后台进程" → 点击应用 → 选择 **结束后台进程** 或 **强制停止**
4. 或直接在主页点 **"一键清理后台"**

> 应用会自动监听授权状态与服务存活状态：服务启动/停止、授权/取消都会即时反映在主页，
> 无需手动刷新。授权对话框由 Shizuku/Whizuku 服务端弹出，各机型样式可能不同，属正常现象。

### 注意事项

- **手表重启后 Shizuku 会停止**，需要重新到 Shizuku 应用里"通过无线调试启动"一次（约 10 秒）
- 无线调试依赖 Wi-Fi：手表与手机需在同一网络，且蓝牙连接不会打断（必要时短暂关蓝牙）
- `am kill` 是安全操作（等同系统回收后台）；`am force-stop` 较激进，可能导致消息推送类应用停更，慎用于微信/Watch 常驻应用
- 不要强制停止 `com.android.systemui`、`com.samsung.android.*` 系统组件，仅建议操作自己认识的第三方应用

## 五、不想装 App？纯 ADB 方案

项目自带 `watch_manage.sh`（电脑上运行，手表连接后即可用）：

```bash
./watch_manage.sh connect <IP>:<端口>   # 连接手表
./watch_manage.sh status                # 查看第三方后台进程与内存
./watch_manage.sh clean                 # 一键清理后台（安全）
./watch_manage.sh kill com.tencent.mm   # 结束某应用后台
./watch_manage.sh stop com.tencent.mm   # 强制停止某应用
```

或直接手动执行：

```bash
adb shell am kill-all                # 一键清理后台
adb shell am force-stop <包名>       # 强制停止
adb shell ps -A -o PID,RSS,NAME      # 查看进程
```

## 六、常见问题

**Q：手表上点"申请 Shizuku / Whizuku 权限"没反应？**
A：服务端（Shizuku/Whizuku）没启动或已停止。先把服务启动起来，回到本应用它会自动识别；
主页显示"服务运行中，尚未授权"时再点申请即可。

**Q：点申请没弹授权框？**
A：之前可能选了"拒绝且不再询问"。到 Shizuku/Whizuku 应用内找到本应用，手动允许即可；
或在手表系统设置里清除本应用数据后重新授权。

**Q：执行失败提示确认服务？**
A：手表重启过 / Shizuku / Whizuku 已停止，重新启动服务即可；也可能是授权被系统回收，
回应用主页重新点一次"申请权限"。

**Q：能开机自启吗？**
A：取决于服务端：Whizuku 及部分分支（Shizuku Next、thedjchi fork 等）支持开机自启/
TCP 保活；官方 Shizuku 以 ADB 方式启动时，重启后需要手动启动一次（Root 方式可自启）。

**Q：OPPO / 小米手表上"申请 Shizuku 权限"弹窗样式不一样？**
A：授权弹窗由 Shizuku 自己提供，各机型样式可能不同，属正常现象；授权一次后长期有效，
只有卸载重装或清数据后才需要重新授权。

## 七、原理说明

- Shizuku / Whizuku 服务端以 `shell`（uid 2000）或 root（uid 0）身份运行，
  天然持有 `FORCE_STOP_PACKAGES`、`KILL_BACKGROUND_PROCESSES` 等系统级权限；
- 本应用通过 Shizuku 的 **UserService**（`ShellService`，以 shell/root 身份运行的独立进程）
  执行 `sh -c` 命令，授权对接全部在应用内完成（状态监听 + 授权对话框回调），
  服务端无需 Root、不限制激活方式，也不需要电脑常驻连接。
