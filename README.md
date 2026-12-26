# 嘉立创 EDA Pro 安卓壳（LCEDAProWrapper）

远程仓库：https://github.com/2327302232/LCEDAProWrapper

把嘉立创 EDA 专业版网页版（`https://pro.lceda.cn/editor`）封装成无浏览器界面元素的安卓应用，在平板上全屏横屏运行。采用**原生 Kotlin + 系统 WebView 单 Activity 壳**，不依赖 AndroidX，APK 体积约 **873 KB**。

- 应用名称：`嘉立创EDA Pro`
- 包名：`com.lceda.wrapper`
- 图标：嘉立创官方 PWA 图标（专业版蓝紫渐变云朵 + PRO），提取自官方 `pro-ui` 资源包的 `pwa-512` 原图，未重绘；512×512 原图保存在 [artwork/ic_launcher_512.png](artwork/ic_launcher_512.png)。
- 已在目标设备 **OPPO Pad 4 Pro**（系统 WebView `com.google.android.webview` 157，Android 16 / targetSdk 36 兼容）上实装验证。

![运行效果](docs/screenshot-editor.png)

## 下载安装（直接用 Release，无需编译）

1. 打开仓库的 [Releases 页面](https://github.com/2327302232/LCEDAProWrapper/releases/latest)，下载附件 **`LCEDAPro-v1.0.apk`**（也可直接点此下载：[v1.0 APK](https://github.com/2327302232/LCEDAProWrapper/releases/download/v1.0/LCEDAPro-v1.0.apk)）。
2. 把 APK 传到安卓平板/手机上点击安装（要求 Android 8.0 / API 26 及以上，首次安装需在系统弹窗里允许“安装未知来源应用”）。
3. 以后同一签名重新出包时直接覆盖安装，登录状态会保留；卸载重装会清空登录状态。

> **Release 会跟着网页版更新吗？**
> - **网页内容更新不用管**：这个 APK 只是一个加载 `https://pro.lceda.cn/editor` 的壳，嘉立创官网日常更新编辑器版本后，你下次打开 App 自动就是最新版网页，不需要重新下载 APK。
> - **APK 本体不会自动升级**：GitHub 上的 Release 附件是固定文件，App 内没有自更新逻辑。只有当我们修改了壳的原生功能/修复兼容性问题并发布新版本 Release 时，才需要重新下载覆盖安装。

---

## 1. 目录结构

```text
/sata/data/edaapk/
├── app/                              # 应用源码与打包模块
│   ├── build.gradle.kts              # compileSdk/targetSdk 36, minSdk 26, 无第三方依赖
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/lceda/wrapper/MainActivity.kt   # 全部壳层逻辑
│       └── res/                      # 图标 mipmap-*、名称、全屏主题
├── android-sdk/                      # 本地 Android SDK（cmdline-tools 20.0 / platform-tools 37.0.4 / build-tools 36.0.0 / android-36）
├── jdk/                              # 完整 JDK 21.0.2（current -> jdk-21.0.2，含 javac）
├── tools/                            # 本地解压的 Gradle 8.14.9（tools/gradle-current -> gradle-8.14.9）
├── gradle/wrapper/                   # Gradle Wrapper（distributionUrl 指向官方在线 zip）
├── downloads/                        # 本地离线 zip 备份（已被 .gitignore 忽略，不上传 GitHub）
├── artwork/                          # 官方图标原图
├── docs/                             # README 引用的效果截图
├── scripts/cdp_monitor.py            # 通过 CDP 抓页面导航/网络/控制台事件的调试脚本
├── android-env.sh                    # 环境变量脚本（JAVA_HOME / ANDROID_HOME / GRADLE_USER_HOME / PATH）
├── build.gradle.kts                  # AGP 8.13.2、Kotlin 2.0.21
├── settings.gradle.kts               # 仓库配置（阿里云镜像优先，避免 Java 直连 Google 断连）
├── gradle.properties                 # JVM 参数、缓存与并行（不含本机绝对路径）
├── local.properties                  # sdk.dir 指向 android-sdk（已 gitignore，每台机器各自生成）
└── .env-backup/                      # 修改 ~/.bashrc、~/.profile 前的原始备份（gitignore）
```

> 编译缓存目录 `.gradle/`、`.kotlin/`、`.gradle-home/` 和 `app/build/` 都在项目内（`GRADLE_USER_HOME` 指向项目内 `.gradle-home`）。特意**不设置** `ANDROID_USER_HOME`，使 ADB 继续使用 `~/.android/adbkey`，不会导致电脑和平板之间的 ADB 授权失效。本机的 `org.gradle.java.home` 写在未纳入版本控制的 `.gradle-home/gradle.properties` 里；换机器后按 `JAVA_HOME` 或自配 JDK 17+ 即可。

---

## 2. 壳层功能与适配说明

### 基础体验
- **全屏沉浸式横屏**：隐藏状态栏和底部导航栏，从屏幕边缘轻扫可临时呼出；`sensorLandscape` 横屏 + 完整 `configChanges`，旋转不会重建 Activity 导致画布丢失。
- **桌面浏览器环境**：桌面 Chrome User-Agent、硬件加速、DOM Storage / Database / JavaScript 开启、禁用长按原生上下文菜单（避免遮挡 EDA 画布右键/长按手势）。
- **返回键逻辑**：先退出视频全屏 → 网页可后退则 `goBack()` → 否则退到后台（不销毁进程）。

### 登录流程适配（重要，改动前必读）
嘉立创的登录链为：`/editor` → `passport.jlc.com/login`（扫码/账号登录）→ `pro.lceda.cn/login?from=editor&code=AC-...`。

官方 `pro.lceda.cn/login` 页面是给**桌面浏览器弹窗**写的：登录成功后它只做 `BroadcastChannel('loginNotifier')` 和 `opener.postMessage` 通知主窗口，然后调用 **`self.close()` 关闭自己**，**不会自己跳回编辑器**。当它在壳的主 WebView 里作为普通页面打开时，调 `self.close()` 会把主画面置成空白/黑屏（早期版本需手动按返回才恢复，2026-12-26 已修复）。

当前处理逻辑（`MainActivity.kt`）：
1. 页面加载阶段注入脚本拦截 `window.close` 和 `window.open`（把 `window.open` 转成主窗口内跳转，并返回代理对象兼容后续 `popup.location = url` 写法）。
2. `onPageFinished` 检测到主 WebView 到达 `pro.lceda.cn/login` 时，先 `CookieManager.flush()` 确保 `lceda_pro_session` 落盘，然后由壳主动 `loadUrl("https://pro.lceda.cn/editor")`。
3. 到达已登录的 `/editor` 后清空登录中间历史记录，按返回键不会再退回登录页。
4. 登录流程中若被兜底重定向到 `lceda.cn` 门户首页或 `www.jlc.com` 首页，会自动拉回 `/editor`；`WebChromeClient.onCloseWindow` 兜底也拉回 `/editor`。

### 文件导入与导出
- **导入**：实现 `onShowFileChooser`，调用系统文件选择器（支持多选）。摄像头/麦克风权限（如扫码工具）走 `onPermissionRequest` 运行时申请。
- **Blob 导出（EDA 常用方式）**：注入 JS hook 拦截 `a[href^="blob:"]` 点击，通过 `fetch` → `FileReader` 转 base64，按 512 KB 分块传给 `@JavascriptInterface AndroidBlobSaver`，原生端拼装后写入 **`内部存储/Download/LCEDA/`**，完成弹 Toast 提示文件名。
- **`data:` 链接下载**：解码后写入 **`Download/LCEDA/`**。
- **普通 http(s) 下载**：走系统 `DownloadManager`（携带 Cookie 和 UA），保存到系统默认 **`Download/` 根目录**并在通知栏提示（与上面目录略有不同，属预期行为）。

---

## 3. 环境配置说明

全部工具链装在项目目录内，并已写入用户级环境配置：
- `android-env.sh`：设置 `JAVA_HOME`、`ANDROID_HOME`、`ANDROID_SDK_ROOT`、`GRADLE_USER_HOME`，并把 cmdline-tools、platform-tools、`tools/gradle-current/bin`、JDK `bin` 加到 `PATH`（自带去重）。
- `~/.bashrc` 和 `~/.profile`：各有 `# >>> edaapk Android SDK & Gradle env >>>` 标记块自动 source 该脚本（原始文件备份在 `.env-backup/`）。
- `android-env.sh` 内默认写死项目路径 `/sata/data/edaapk`。若换路径或从 GitHub 重新 clone 到其他目录，改 `android-env.sh` 的四处路径，并在项目根目录新建 `local.properties` 写上 `sdk.dir=/你的路径/android-sdk`（SDK 也可用本机已有的 Android SDK），然后 `source ./android-env.sh` 再编译。
- `settings.gradle.kts` 把阿里云 Maven 镜像放在 `google()` / `mavenCentral()` 之前：本机 Java 直连 `dl.google.com` 下载 aapt2 时会被断开 TLS 握手，走镜像可稳定拉取。

### 本地构建环境版本
| 组件 | 版本 | 位置 |
| --- | --- | --- |
| JDK | OpenJDK 21.0.2（完整 JDK，非系统 JRE） | `jdk/current` |
| Gradle | 8.14.9 | wrapper 本地 zip / `tools/gradle-current` |
| Android Gradle Plugin | 8.13.2 | `build.gradle.kts` |
| Kotlin | 2.0.21 | `build.gradle.kts` |
| Build-Tools / Platform | 36.0.0 / android-36 (rev 2) | `android-sdk/` |
| SDK Command-line Tools | 20.0（经典 Java 版 `sdkmanager`） | `android-sdk/cmdline-tools/latest` |
| Platform-Tools (adb) | 37.0.4 | `android-sdk/platform-tools` |

> 备注：`commandlinetools` 24.0 的新版 `sdkmanager` 是引导壳，运行时会往 `~/.android/cli`、`~/.android/bin` 下载额外运行时，因此本项目固定使用经典 20.0 版。`platform-tools` 37.0.4 当时通过官方 zip 校验 SHA1 后手动解压安装。

`downloads/` 目前只保留本地备份 `gradle-8.14.9-bin.zip`（约 137 MB）。wrapper 的 `distributionUrl` 使用官方在线地址 `https://services.gradle.org/distributions/gradle-8.14.9-bin.zip`；本机 `.gradle-home` 里已预置了对应缓存，本机编译不会重复下载。`downloads/` 整个目录已被 `.gitignore` 忽略（超过 GitHub 单文件 100 MB 上限）。从 GitHub clone 到新机器时首次执行 `./gradlew` 会自动下载 Gradle 8.14.9。

---

## 4. 编译与安装（日常操作）

```bash
# 1. 进入项目并加载环境（新开的交互式终端一般已自动加载，保险起见可手动 source）
cd /sata/data/edaapk
source ./android-env.sh

# 2. 编译 Debug APK（约 873 KB）
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 3. 安装到平板（覆盖安装，保留登录态）
# 注意：电脑上可能同时连着模拟器，务必用 -s 指定平板序列号！
adb devices
adb -s 3aaf9fbd install -r app/build/outputs/apk/debug/app-debug.apk

# 4. 启动应用
adb -s 3aaf9fbd shell am start -n com.lceda.wrapper/.MainActivity
```

其他常用命令：
```bash
# 清掉 App 全部数据（会退出登录，回到扫码登录页，用于测试登录流程）
adb -s 3aaf9fbd shell pm clear com.lceda.wrapper

# 抓平板屏幕截图到电脑（不使用电脑屏幕截屏）
adb -s 3aaf9fbd exec-out screencap -p > screen.png

# 只看本壳日志（JS console 会打到 WebConsole tag）
adb -s 3aaf9fbd logcat -s LCEDAWrapper WebConsole chromium
```

### 签名说明
- 当前安装的是 **debug 包**，用 `~/.android/debug.keystore` 自动签名。
- `app/build.gradle.kts` 里的 `release` 配置未配置 release keystore；若要出正式 release 包或换签名安装，需先卸载旧包再安装（卸载会清除 WebView 登录态）。

---

## 5. 调试工具

`scripts/cdp_monitor.py` 通过 Chrome DevTools Protocol（`WebView.setWebContentsDebuggingEnabled(true)` 已开启）直连平板上的 WebView，持续把主框架导航、网络请求/响应状态、弹窗事件、JS 异常、`console` 日志、渲染进程崩溃记录写入 `build/debug-logs/cdp-events.jsonl`。相比 `adb logcat`，它不会因日志缓冲区滚动而丢登录前后的关键跳转。

```bash
source ./android-env.sh
# 依赖 Python websockets 库；默认连接序列号 3aaf9fbd，可用 LCEDA_SERIAL 覆盖
LCEDA_SERIAL=3aaf9fbd python3 scripts/cdp_monitor.py
```

---

## 6. 已知日志与边界说明
- 日志里偶发 `Uncaught (in promise) TypeError: Cannot set property fetch of #<Window> which has only a getter (monitor.js)`：嘉立创官方埋点监控脚本尝试覆写只读的 `window.fetch`，**不影响登录和编辑器运行**，无需处理。
- WebGL / WebGPU 相关 `rgba8unorm` 警告是编辑器画布在 WebGPU 下的格式转换提示，实测画布可正常加载。
- SSL 证书错误一律 `handler.cancel()`（不放行不安全证书）；`usesCleartextTraffic="false"`、`allowBackup="false"`。
- 登录跳转黑屏问题已于 **2026-12-26** 修复并用 SSO 自动回跳链实测通过（回调后约 6 秒自动进入 `/editor` 且保持登录态，历史栈清空）。真实工程内的 3D 预览、Gerber/固件等导出格式若遇到异常，优先用 `scripts/cdp_monitor.py` 抓现场再定位。
