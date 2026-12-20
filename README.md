# RayNeo Air3s XR

把雷鸟 Air 3s / Air 3s Pro 接到 Android 手机上，在眼镜里打开一个可操作的桌面，或者用独立浏览器看网页和 VR 视频。手机负责触控板、系统键盘和播放控制。

## 你可以用它做什么

- **在眼镜里用 Android 应用。** 用 XR Desk 打开兼容的应用，在工作区之间切换。手机屏幕留给触控板，点「输入」可以用手机的系统键盘。
- **在眼镜里浏览网页和看视频。** VR 浏览器可以直接从手机启动，也可以从 Desk 打开。普通网页按平面显示，支持的 WebXR 页面和立体视频可以进入双目模式。
- **保存眼镜里的画面。** 在 XR Desk 手机面板点「截屏」，PNG 会保存到手机相册的「XR Desk」相册。

## 下载 0.1.0

需要一副 **雷鸟 Air 3s 或 Air 3s Pro**，以及一台运行 **Android 11 或以上**且支持 **USB-C 视频输出**的手机。能通过 USB-C 充电的接口也可能缺少视频输出能力。

| 下载 | 适合 |
| --- | --- |
| [XR Desk · XRDesk.apk](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/download/0.1.0/XRDesk.apk) | 在眼镜里打开 Android 应用、管理工作区和截屏 |
| [VR 浏览器 · VRBrowser.apk](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/download/0.1.0/VRBrowser.apk) | 直接上网，体验兼容的 WebXR 页面和立体视频 |

Desk 可以单独使用。VR 浏览器可从手机桌面直接启动，使用眼镜需要同一批次的 Desk 提供 Runtime。版本说明和校验文件见 [0.1.0 Release](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/tag/0.1.0)。

## 第一次使用

### XR Desk

1. 用 USB-C 连接眼镜，从手机上打开 **XR Desk**。
2. 点「设置 → 无障碍 → 打开无障碍设置」，启用 **XR Desk Input**。这项服务负责把手机操作发到眼镜副屏，并提供副屏截屏。
3. 回到手机控制面板，点「连接眼镜」。在眼镜里打开应用后，可以在手机触控板上移动光标和点按。默认双指上下滑动可滚动，三指上划可打开工作区。
4. 需要打字时点手机上的「输入」，需要保存画面时点「截屏」。

### VR 浏览器

1. 连接眼镜，从手机桌面打开 **VR 浏览器**，或从 Desk 的应用列表启动。
2. 用手机触控板操作眼镜里的网页。点手机上的「输入」可输入网址或文字。想快速试用，可以在浏览器里打开内置页面 `https://xrdesk.local/`。
3. 在兼容的页面上点网页自己的 VR 入口，或使用浏览器提供的立体视频模式。系统询问是否允许访问 USB 眼镜时，点「允许」。
4. 如果手机上也装有 Desk，浏览器里三指上划可回到 Desk。再从 Desk 打开浏览器，可以回到原来的页面。

### 手机手势

在「设置 → 光标控制」中切换模式。在「手势绑定」中选择要编辑的模式，点「滑动」可以分别配置横向和纵向。Desk 和 VR 浏览器共用这两套配置。

| 默认操作 | 触控板 | 陀螺仪 |
|---|---|---|
| 移动光标 | 单指滑动 | 用手机顶部指向目标 |
| 点击 | 单指轻点 | 单指轻点，支持即时连点 |
| 返回 | 双指轻点 | 单指长按约 0.4 秒 |
| 横向或纵向滚动 | 双指滑动 | 单指或双指滑动 |
| 拖动 | 单指轻点后按住滑动 | 双指按住后转动手机 |
| 打开工作区 | 三指上滑 | 双指轻点或三指上滑 |

陀螺仪模式下，三指轻点可将当前指向设为中心。若将单指双击改为返回，单击会等待约 200 毫秒。升级时保留已保存的自定义绑定。

## 权限与常见问题

| 系统提示或设置 | 何时需要 |
| --- | --- |
| **允许安装未知应用** | 从 GitHub 下载 APK 后，如果系统要求授权，只需允许用于打开 APK 的浏览器或文件管理器安装。 |
| **无障碍 · XR Desk Input** | Desk 用它定位当前窗口和输入框、发送手势并截取副屏。单独使用 VR 浏览器时无需开启。 |
| **允许受限设置** | 如果 Android 13 或以上系统阻止开启 Desk 的无障碍服务，在「系统设置 → 应用 → XR Desk → 更多」里选择「允许受限设置」，然后再开启无障碍。菜单名称可能因手机而异。 [Android 官方说明](https://support.google.com/android/answer/12623953?hl=zh-Hans) |
| **访问 USB 设备** | 当应用需要切换眼镜显示模式或读取头部姿态时，Android 可能会弹出这项授权。 |
| **无线调试与配对通知** | 在 Desk 的「设置 → 无线 ADB」中配对。Android 12 起可用副屏返回助手，Android 13 起可试用固定 SBS。两个功能共用一次配对。Android 13 或以上的配对通知需要通知权限。 |

- **重开 XR Desk 后又提示无障碍**。看到「已启用，等待系统连接」时，保持系统开关开启，服务接回后面板会自动更新。若系统设置里的 XR Desk Input 开关已经关闭，需手动重新启用。Android 14 在「强行停止」应用时会清除这项启用记录。[Android 14 系统实现](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/services/accessibility/java/com/android/server/accessibility/AccessibilityManagerService.java#L740-L771)
- **小米从最近任务划卡后恢复无障碍**。先在系统设置启用 XR Desk Input，再打开 XR Desk 的「划卡后自动恢复无障碍」。此选项默认关闭，在 XR Desk 完成无线 ADB 配对后，可直接在 Desk 或 VR 浏览器的设置中点击「授权划卡恢复」，查看恢复权限是否已授予。也可用电脑一次性授权：`adb shell pm grant com.xrdesk android.permission.WRITE_SECURE_SETTINGS`。部分澎湃 OS 设备还需在开发者选项开启「USB 调试（安全设置）」才能授权。此功能在从手机桌面重开时检查上一次退出是否为小米的划卡清理，只恢复先前已连接的 XR Desk Input。副屏返回助手的配对和授权独立于此选项。
- **眼镜没有出画面**。先确认同一台手机和线材能让眼镜显示手机画面，再重连并打开应用。
- **三指手势没反应**。检查系统是否抢占了手势。小米手机可在「系统设置 → 更多设置 → 快捷手势」检查三指下滑截屏和三指长按区域截屏。
- **网页进不了 VR**。此版本支持部分 WebXR API 和立体视频，效果取决于网站和播放器。第三方原生 VR APK 暂不支持直接运行。

## 反馈

试用后欢迎提交 [GitHub Issue](https://github.com/Guoweix/RayNeo_Air3s_XR/issues/new)。写上眼镜型号、手机型号、Android 版本、用的是哪个 APK、你原本想做什么，以及卡在哪一步。能附上复现步骤或截图更好。

## 开源许可证

项目原创代码和文档采用 [MIT 许可证](LICENSE)。适用范围、第三方库和素材的上游条款见 [第三方许可说明](THIRD_PARTY_NOTICES.md)。

## 从源码构建

需要 JDK 21、Android SDK Platform 35 和 Build Tools 35.0.0。构建脚本会下载并校验依赖。以下以 SDK 安装在 `$HOME/Android` 为例。

```bash
export JAVA_HOME="$HOME/Android/jdk21"
export ANDROID_HOME="$HOME/Android/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
bash build.sh
```

生成 `build/app-signed.apk` 和 `build/browser-signed.apk`。发布包使用开发签名，覆盖已有安装时 Android 要求签名一致。

XR Ctrl 调试工具可以单独构建。运行 `bash apps/xr-ctrl/build.sh`，APK 生成在 `apps/xr-ctrl/build/app-signed.apk`。

## 源码结构

| 目录 | 内容 |
| --- | --- |
| [apps/xr-desk](apps/xr-desk/) | 眼镜桌面、工作区、副屏输入和截屏 |
| [apps/vr-browser](apps/vr-browser/) | 独立 VR 浏览器、WebXR 适配和内置网页 |
| [apps/xr-ctrl](apps/xr-ctrl/) | 雷鸟眼镜的 USB、IMU 与显示模式调试工具 |
| [runtime](runtime/) | Desk 和浏览器共用的服务、AIDL、显示会话、姿态和手机控制面板 |
| [drivers/rayneo](drivers/rayneo/) | 雷鸟 USB HID 收发、指令及传感器数据包解析 |
| [tests](tests/) | 工作区、Runtime 和浏览器的模拟器回归 |

两个应用共用 Runtime 客户端，Desk 独占 Runtime 宿主和眼镜驱动。接入方式见 [Runtime 架构](docs/RUNTIME.md)。XR Ctrl 直接调用驱动层。模拟器配置与测试命令见 [开发与测试说明](docs/EMULATOR.md)。
