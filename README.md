# RayNeo Air3s XR

面向雷鸟 Air 3s / Air 3s Pro 的 Android XR 工作区和浏览器。眼镜作为独立副屏显示桌面或网页，手机作为触控板、键盘入口和控制面板。两个应用可以单独安装，安装在同一台手机上可使用共用的 XR Runtime 切换任务和显示模式。

## 下载与启动

在 [GitHub Releases](https://github.com/Guoweix/RayNeo_Air3s_XR/releases) 下载所需 APK。两个安装包都要求 Android 11 或更新版本，手机需要支持通过 USB-C 向眼镜输出画面。

| APK | 用途 |
| --- | --- |
| `XRDesk.apk` | 眼镜桌面、应用启动与工作区切换、手机触控板和副屏截屏 |
| `VRBrowser.apk` | 独立 XR 浏览器，可从手机启动，也可从 Desk 的应用列表启动 |

1. 连接眼镜并打开 **XR Desk**。在 Desk 的「设置 → 无障碍 → 打开无障碍设置」启用 **XR Desk Input**，再回到控制面板，点「连接眼镜」。
2. 在手机触控板上移动光标，双指滚动，或用「输入」调用手机系统键盘。在浏览器中三指上划可回到 Desk，再打开浏览器可继续原来的页面。
3. 点 Desk 控制面板的「截屏」，眼镜副屏的 PNG 会保存到手机相册的 **XR Desk** 相册（`Pictures/XR Desk`）。
4. 在支持的网页上进入 WebXR 或立体视频模式时，浏览器向 Runtime 申请双目输出，退出后恢复普通网页的单目输出。需要测试时，可打开浏览器内置的 `https://xrdesk.local/` 页面。

## 当前能力

- **工作区与应用分类**：Desk 根据安装包的启动入口区分普通 Android 应用、项目自己的 XR 应用和第三方 VR 应用。第三方 VR 应用的 Runtime 适配仍在开发。
- **共享 Runtime**：负责眼镜副屏、单目与双目模式、头部姿态和基础输入设置。Desk 与浏览器使用同一套手机控制面板。浏览器在可控制视频时插入播放控件和专属设置。
- **WebXR**：提供部分 WebXR API，网页的兼容性取决于它使用的功能和播放器。Air 3s Pro 的每眼视场使用估算参数，尚待光学实测校准。

## 从源码构建

需要 JDK 21、Android SDK Platform 35 和 Build Tools 35.0.0。构建脚本会下载并校验依赖。设置环境变量后，在仓库根目录运行：

```bash
export JAVA_HOME="$HOME/Android/jdk21"
export ANDROID_HOME="$HOME/Android/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
bash android-xr-desktop/build.sh
```

生成 `android-xr-desktop/build/app-signed.apk` 和 `android-xr-desktop/build/browser-signed.apk`。发布包使用开发签名；其他签名构建的同包名应用无法直接覆盖安装。

| 路径 | 内容 |
| --- | --- |
| [android-xr-desktop](android-xr-desktop/) | XR Desk、打包脚本和模拟器测试 |
| [android-xr-desktop/browser](android-xr-desktop/browser/) | 独立 VR 浏览器 |
| [shared/runtime](shared/runtime/) | 设备、显示、姿态与手机面板共用实现 |
| [android-xr-ctrl](android-xr-ctrl/) | 眼镜控制调试工具 |

模拟器配置、双屏部署与回归命令见 [开发与测试说明](android-xr-desktop/EMULATOR.md)。
