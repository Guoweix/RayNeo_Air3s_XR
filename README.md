# XR Desk · 雷鸟眼镜的 Android 桌面

把雷鸟 Air 3s / Air 3s Pro 接上 Android 手机，**眼镜里显示应用，手机变成触控板和键盘**。你可以在眼镜里看日历、切回刚才的网页，或用 VR 浏览器看兼容的立体视频。

**0.1.0 预发布版**　[下载 XR Desk](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/download/0.1.0/XRDesk.apk) · [下载 VR 浏览器](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/download/0.1.0/VRBrowser.apk) · [第一次使用](#第一次使用) · [手势与常见问题](docs/USAGE.md)

<p align="center">
  <a href="docs/images/workspace.png"><img src="docs/images/workspace.png" width="78%" alt="眼镜桌面上方是时钟、日历、设置和浏览器四张工作区卡片，下方是应用列表"></a>
  <a href="docs/images/phone.png"><img src="docs/images/phone.png" width="19.75%" alt="手机控制面板，上方提供连接、桌面、设置、输入和截屏，下方是触控板"></a>
</p>

左边是眼镜里的桌面，右边是手机触控板。用手指移动光标，点上排卡片切回已打开的应用，点下排图标启动应用。

> 图为当前源码在 Android 14 双屏模拟器上的运行截图，点击可看原图。

## 我的手机能用吗？

需要 **Android 11 或以上**、支持 **USB-C 视频输出**的手机，以及雷鸟 **Air 3s / Air 3s Pro**。先用支持视频传输的线把眼镜直接接到手机，确认眼镜里能看到手机画面。USB-C 接口能充电，并不代表能输出视频。

## 该装哪个？

| 想做什么 | 下载 0.1.0 预发布版 |
| --- | --- |
| 在眼镜里打开手机应用、切换工作区、截屏 | [XRDesk.apk](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/download/0.1.0/XRDesk.apk) |
| 浏览网页、看立体视频、体验 WebXR | [VRBrowser.apk](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/download/0.1.0/VRBrowser.apk) |

第一次体验建议先装 **XR Desk**。两种用途都需要就装两个。[0.1.0 发布说明与校验文件](https://github.com/Guoweix/RayNeo_Air3s_XR/releases/tag/0.1.0)

> **版本区别**　0.1.0 的两个应用可分别使用。当前源码版由 XR Desk 提供眼镜驱动，使用 VR 浏览器时也要安装同一次构建的 XR Desk，可以直接从手机启动浏览器。请勿混装两个版本。

## 第一次使用

1. **接上眼镜。** 打开 XR Desk，在「设置」里点「打开无障碍设置」，启用 **XR Desk Input**。它负责把触控操作发往眼镜屏幕，也用于截屏。基本操作无需无线调试。
2. **打开桌面。** 回到 XR Desk，点「连接眼镜」。在手机触控板上单指滑动，把眼镜里的光标移到「时钟」，轻点一下。
3. **切换应用。** 在触控板上三指上滑，时钟就会出现在上排。再打开日历，再三指上滑，点上排的时钟卡片就能切回去。

| ① 连接后，从下方选择应用 | ② 点开时钟，应用占满眼镜屏幕 |
| :---: | :---: |
| [![初次连接时的空工作区和应用列表](docs/images/desktop.png)](docs/images/desktop.png) | [![在眼镜副屏打开 Android 时钟](docs/images/clock.png)](docs/images/clock.png) |

**常用操作**　双指上下滑动可滚动，双指轻点可返回。要打字，先点眼镜里的输入框，再点手机上的「输入」。点「截屏」可把眼镜画面保存到手机的「XR Desk」相册。

[查看完整手势、权限说明和小米手机设置](docs/USAGE.md)

## 试试 VR 浏览器

从手机桌面或 XR Desk 的应用列表打开 **VR 浏览器**。在浏览器地址栏输入 `https://xrdesk.local/index.html`，就能打开内置演示页。点 **Enter VR** 体验双目显示，或点 **180° Stereo Video** 试播在线视频。系统询问是否允许访问 USB 眼镜时，允许后才能切换显示模式和读取头部姿态。

<details>
<summary>查看浏览器内置演示页截图</summary>

![VR 浏览器地址栏和内置 WebXR 演示页](docs/images/browser.png)

</details>

普通网页可以平面浏览。VR 效果取决于网站和播放器对 WebXR 的支持，目前不支持直接运行第三方原生 VR 应用。

## 遇到问题？

- **眼镜没有画面**　先检查手机的视频输出能力和线材，再重新连接眼镜。
- **无法启用 XR Desk Input**　查看[受限设置和无障碍排查](docs/USAGE.md#权限与常见问题)。
- **应用打不开或切不回去**　部分应用会限制外接屏显示。欢迎[提交问题](https://github.com/Guoweix/RayNeo_Air3s_XR/issues/new)，附上眼镜型号、手机型号、Android 版本、应用名称和复现步骤。

## 开发与测试

[从源码构建](#从源码构建) · [模拟器与真机测试](docs/EMULATOR.md) · [Runtime 架构](docs/RUNTIME.md) · [设备驱动接口](docs/RUNTIME-DEVICES.md)

当前主分支还加入了外接键盘候选预览、固定双目模式下的界面缩放，以及共用的眼镜驱动接口。这些改动未包含在上面的 0.1.0 下载包中。

### 从源码构建

需要 JDK 21、Android SDK Platform 35 和 Build Tools 35.0.0。构建脚本会下载并校验依赖。以下以 SDK 安装在 `$HOME/Android` 为例。

```bash
export JAVA_HOME="$HOME/Android/jdk21"
export ANDROID_HOME="$HOME/Android/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
bash build.sh
```

生成 `build/app-signed.apk` 和 `build/browser-signed.apk`。本地构建使用开发签名。覆盖安装时，Android 要求签名一致。

XR Ctrl 调试工具可以单独构建。运行 `bash apps/xr-ctrl/build.sh`，APK 生成在 `apps/xr-ctrl/build/app-signed.apk`。

### 源码结构

| 目录 | 内容 |
| --- | --- |
| [apps/xr-desk](apps/xr-desk/) | 眼镜桌面、工作区、副屏输入和截屏 |
| [apps/vr-browser](apps/vr-browser/) | 独立 VR 浏览器、WebXR 适配和内置网页 |
| [apps/xr-ctrl](apps/xr-ctrl/) | 雷鸟眼镜的 USB、IMU 与显示模式调试工具 |
| [runtime](runtime/) | Desk 和浏览器共用的服务、AIDL、显示会话、姿态和手机控制面板 |
| [drivers/rayneo](drivers/rayneo/) | 雷鸟 USB HID 收发、指令及传感器数据包解析 |
| [tests](tests/) | 工作区、Runtime 和浏览器的模拟器回归 |

两个应用共用 Runtime 客户端，Desk 独占 Runtime 宿主和眼镜驱动。接入方式见 [Runtime 架构](docs/RUNTIME.md)。XR Ctrl 直接调用驱动层。模拟器配置与测试命令见 [开发与测试说明](docs/EMULATOR.md)。

## 开源许可证

项目原创代码和文档采用 [MIT 许可证](LICENSE)。第三方库和素材的授权范围见[第三方许可说明](THIRD_PARTY_NOTICES.md)。
