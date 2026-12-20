# 许可范围与第三方组件

仓库根目录的 [MIT 许可证](LICENSE) 适用于 Guoweix 有权授权的项目原创代码和文档。各第三方组件、素材及其既有声明仍按相应上游条款处理。

`drivers/rayneo/src/com/rayneo/imu/` 中，目前明确列入 MIT 授权范围的是 Android USB HID 收发实现 `XrHidReports.java`。该目录中的其他文件先保留现有来源状态。`XrProtocol.java` 使用的雷鸟 USB 命令编号和数据包布局可追溯至 XRLinuxDriver 收录的 SDK 头文件。 [XRPacket.h](https://github.com/wheaney/XRLinuxDriver/blob/de999a3/modules/rayneoSDKHeaders/device/usb/XRPacket.h) · [XRDeviceState.h](https://github.com/wheaney/XRLinuxDriver/blob/de999a3/modules/rayneoSDKHeaders/device/usb/XRDeviceState.h)

## 构建依赖

以下版本由 [构建脚本](build.sh) 固定。表中的许可链接指向上游，便于核对组件的版权声明和分发条款。

| 组件 | APK | 上游许可与声明 |
| --- | --- | --- |
| LibADB Android 3.1.1 | XR Desk | 双许可 `Apache-2.0 OR GPL-3.0-or-later`，本项目采用 Apache-2.0 选项。个别文件适用单独声明。 [COPYING](https://github.com/MuntashirAkon/libadb-android/blob/3.1.1/COPYING) · [LICENSES](https://github.com/MuntashirAkon/libadb-android/tree/3.1.1/LICENSES) |
| SPAKE2 Android 2.2.1 | XR Desk | LGPL 3.0。随包的原生 SPAKE2-C 库为 LGPL 3.0 或更新版本，部分代码另有许可。 [Android 库许可](https://github.com/MuntashirAkon/spake2-java/blob/2.2.1/LICENSE) · [原生库源码和许可](https://github.com/MuntashirAkon/spake2-c/tree/0d15933e5ba3e662cb01245a7ac0dc9fca3eac31) |
| Conscrypt Android 2.5.3 | XR Desk | Apache-2.0，另有上游 NOTICE 及原生 BoringSSL 依赖。 [LICENSE](https://github.com/google/conscrypt/blob/2.5.3/LICENSE) · [NOTICE](https://github.com/google/conscrypt/blob/2.5.3/NOTICE) · [BoringSSL 许可](https://boringssl.googlesource.com/boringssl/+/HEAD/LICENSE) |
| Bouncy Castle Provider 1.81 | XR Desk | Bouncy Castle 许可证。 [上游许可](https://github.com/bcgit/bc-java/blob/r1rv81/LICENSE.html) |
| AndroidX WebKit 1.12.1 | VR 浏览器 | Apache-2.0，许可文件位于上游 AAR 的 `META-INF/androidx/webkit/webkit/LICENSE.txt`。 [上游版本](https://developer.android.com/jetpack/androidx/releases/webkit#1.12.1) · [上游 AAR](https://dl.google.com/dl/android/maven2/androidx/webkit/webkit/1.12.1/webkit-1.12.1.aar) |

分发 APK 时还需按实际打包组件的条款附上许可文本和适用的声明。包含 LGPL 组件的构建另有对应源码、替换或重新组合等要求。

浏览器演示页通过网络加载 Immersive Web 的示例视频。该视频文件未打包进 APK，其使用和分发适用素材自身的条款。 [示例页](https://immersive-web.github.io/webxr-samples/stereo-video.html)

## VQF

HeadImuFusion 的 Java 实现改编自 [Daniel Laidig 的 VQF](https://github.com/dlaidig/vqf/tree/86ba56bdd3158b9b05f9f9fe5596866ba326438c/vqf/cpp)，采用 MIT 许可。时间步长、低通滤波器状态、静止判断与卡尔曼更新针对眼镜输入做了调整。[许可原文](apps/xr-desk/assets/VQF-LICENSE.txt) 随 Desk APK 分发。
