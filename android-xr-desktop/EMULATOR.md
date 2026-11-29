# XR Desk 双屏模拟器开发

开发机上的 AVD 名称是 `XRDesk_API34`。以下命令使用用户目录中的 Android SDK 和 JDK 21。

```bash
export ANDROID_HOME="$HOME/Android/sdk"
export JAVA_HOME="$HOME/Android/jdk21"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

新机器可用 Android SDK Command-Line Tools 安装所需组件并创建 AVD。

```bash
sdkmanager 'emulator' 'platform-tools' 'platforms;android-35' \
    'build-tools;35.0.0' 'system-images;android-34;default;x86_64'
avdmanager create avd -n XRDesk_API34 -d pixel_6 \
    -k 'system-images;android-34;default;x86_64'
```

## 启动与部署

在单独的终端启动 AVD。等待这个设备的 `sys.boot_completed` 为 `1` 后部署。

```bash
"$ANDROID_HOME/emulator/emulator" -avd XRDesk_API34 -port 5554 \
    -no-window -gpu software -memory 3072 -cores 4 -no-audio -no-snapshot
```

在本目录执行：

```bash
bash build.sh
adb -s emulator-5554 install -r build/app-signed.apk
adb -s emulator-5554 emu multidisplay add 1 1920 1080 160 0
adb -s emulator-5554 shell am start -n com.xrdesk/.MainActivity
```

通过 XR Desk 的「无障碍」按钮开启 XR Desk Input，再点「启动」。在专用 AVD 上，测试脚本也可以设置无障碍服务。查看布局时，在已有的远程桌面会话中启动同一个 AVD，省去 `-no-window`。有窗模式也可以从 Emulator 的 Extended controls 管理同一个原生副屏。Android 14 的无障碍服务会跟踪这个原生副屏的窗口，因此可以验证触控注入和应用切换。模拟器命令中的 `1` 是副屏槽位，Android 逻辑显示 ID 以 `dumpsys display` 为准。

```bash
adb -s emulator-5554 shell dumpsys display
adb -s emulator-5554 shell dumpsys activity activities
adb -s emulator-5554 emu screenrecord screenshot --display 1 /tmp
adb -s emulator-5554 emu multidisplay del 1
```

## 回归测试

```bash
bash tests/emulator.sh
```

脚本会核对 AVD 名称，构建并安装 XR Desk、独立测试应用和测试运行器。它会发送真实的 Android 多触点事件，检查页面状态、任务所在的显示器以及关闭后的任务记录。报告见 `build/emulator-tests/results.txt`。
