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
adb -s emulator-5554 install -r build/browser-signed.apk
adb -s emulator-5554 emu multidisplay add 1 1920 1080 160 0
adb -s emulator-5554 shell am start -n com.xrdesk/.MainActivity
```

通过 XR Desk 的「设置 → 系统设置授权 → 打开无障碍设置」开启 XR Desk Input，回到触控板后点「连接眼镜」。设置页也提供三指手势说明和副屏返回设置。在专用 AVD 上，测试脚本也可以设置无障碍服务。查看布局时，在已有的远程桌面会话中启动同一个 AVD，省去 `-no-window`。有窗模式也可以从 Emulator 的 Extended controls 管理同一个原生副屏。Android 14 的无障碍服务会跟踪这个原生副屏的窗口，因此可以验证触控注入和应用切换。模拟器命令中的 `1` 是副屏槽位，Android 逻辑显示 ID 以 `dumpsys display` 为准。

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


## 副屏返回助手

首次使用时，在手机端点「设置 → 无线 ADB → 配对无线 ADB → 打开设置」。在系统无线调试页面选择「使用配对码配对设备」，保持系统弹窗打开，点屏幕顶部的「XR Desk 配对」。用面板的小键盘输入六位码；可进一步点「配对端口」，填入系统配对窗口冒号后的端口。成功后回到 XR Desk 会自动连接助手。通知栏和应用内输入是备用方式。连接发现失败时，可点「连接助手」，从重试窗口填写无线调试主页面所列的连接端口。

从应用列表打开 XR Desk 时，副屏返回默认开启。无线调试开启且已有配对时，XR Desk 会自动在本机启动助手。关闭 XR Desk 后助手退出，配对继续保留，下次打开无需再次输入配对码。按 Home 暂时切到后台会保留助手。关闭副屏返回开关后，本次打开期间双指轻点只使用设备可用的系统导航方式。设备重启后，打开无线调试并再打开 XR Desk 即可继续使用。

助手处理 XR Desk 的副屏 Back 和已有应用任务复用请求。固定 SBS 的创建和释放请求来自 Desk 的独立 Runtime 进程。配对和启动连接限制在本机回环地址，ADB 身份用 Android Keystore 加密后保存在本地。配对码只在配对期间使用。需要手动撤销配对时，可在系统的「无线调试 → 已配对的设备」移除 XR Desk。

调试时，也可以先打开 XR Desk，再用电脑上的 ADB 启动或停止同一个助手：

```bash
bash apps/xr-desk/back-helper.sh -s <设备序列号>
bash apps/xr-desk/back-helper.sh --stop -s <设备序列号>
```

在专用模拟器验证助手与双指手势时，运行 `XRDESK_BACK_HELPER_ONLY=true bash tests/emulator.sh`。脚本还会验证关闭界面和强行停止时助手都会退出。

助手专项先在手机上进入 XR Alpha 详情页，记录任务 ID，再从眼镜抽屉启动和重新激活，核对详情页、双指返回、移除卡片与原任务归属。运行 `XRDESK_FIXED_SBS_ONLY=true XRDESK_BACK_HELPER_ONLY=true bash tests/emulator.sh` 可在固定 SBS 下追加检查，确认释放虚拟屏后同一任务回到手机。

构建时会下载并校验固定版本的配对依赖。LibADB Android 使用 Apache-2.0 选项，配套加密依赖的许可证见上游项目。[LibADB Android](https://github.com/MuntashirAkon/libadb-android/blob/master/COPYING) · [SPAKE2 Java](https://github.com/MuntashirAkon/spake2-java) · [Conscrypt](https://github.com/google/conscrypt/blob/master/LICENSE) · [Bouncy Castle](https://www.bouncycastle.org/licence/)

## 浏览器和 WebXR 原型

`build.sh` 用同一签名构建 Desk 和独立 VR 浏览器。浏览器可从手机图标直启，或从 Desk 应用抽屉启动。手机显示浏览器的控制面板，眼镜副屏显示网页。内置视频播放时，面板会增加播放、暂停、进度和快进快退，设置里会出现快进步长和双指轻点绑定。视频退出后，这些控件与绑定会一起撤下。

在专用模拟器上验证两个 APK 共用一个设备宿主、宿主被结束后的恢复及并发启动：

```bash
bash tests/runtime-emulator.sh
```

常规回归、视频和手机编辑框回退分别运行：

```bash
XRDESK_BROWSER_ONLY=true bash tests/emulator.sh
XRDESK_BROWSER_FEATURE=video bash tests/emulator.sh
XRDESK_BROWSER_FEATURE=fallback bash tests/emulator.sh
```

测试日志用 `adb -s emulator-5554 logcat -s XrRuntime XRDeskWebXR` 查看。视频专项播放社区样片，需要模拟器可访问视频源。


在仓库根目录设置上文的 Android SDK 和 JDK 环境变量，然后运行：

```bash
XRDESK_BROWSER_ONLY=true bash tests/emulator.sh
```

测试从眼镜桌面的「VR 浏览器」入口启动。手机触控板依次打开本地详情页、双指滚动、点击确认按钮、双指轻点返回，再点击页面的 Enter VR。页面会在 XR 帧回调里检查左右眼视图、同一场景的像素视差，以及没有 IMU 样本时姿态保持稳定。脚本采集副屏槽位 1 的画面，然后用双指返回结束会话并确认恢复网页。页面上的 Exit VR 也可以退出会话。

输出都在 `build/emulator-tests/`：

- `results.txt` 记录手机输入和会话退出的检查。
- `webxr-page.log` 记录页面断言，其中左右眼目标中心坐标分别以各自视口为原点。
- `webxr-sbs.png` 是退出前采集的副屏图像。

浏览器仅允许随 APK 打包的本地测试页和资源。WebView 用 HTTPS 虚拟源读取这些资源，文档最前面的同步脚本安装 WebXR。当前原型支持 WebGL2 的 `immersive-vr`，使用模拟 yaw/pitch 和固定 64 mm 瞳距。页面通过 XR layer 绘制到双目帧缓冲，运行时将帧缓冲拷贝到副屏 WebView 的画布。

## 外部网页的立体视频

在 XR 浏览器地址栏打开 [Immersive Web 的 Stereo Video Player](https://immersive-web.github.io/webxr-samples/stereo-video.html)，勾选 **Autoplay when VR starts** 后点 **ENTER VR**。样片是《Big Buck Bunny》，在双目影院场景里播放。可通过浮层「退出 VR」回到原网页，再点 **ENTER VR**。

```bash
XRDESK_BROWSER_FEATURE=external-video XRDESK_BROWSER_WIDTH=3840 bash tests/emulator.sh
```

专项检查外部 HTTPS 页面发起的 WebXR 会话、VP8 解码、退出和再次进入。副屏截图中的 `external-video-playing` 和 `external-video-turned` 对应模拟头部朝向为零和转头约 30° 的画面。

## M4a 头部姿态回归

```bash
XRDESK_IMU_CHECKS=true bash tests/emulator.sh
```

测试进入浏览器的本地 WebXR 页面，通过与真机完全相同的只读 `xrDeskPose.read()` 桥接注入姿态。页面检查左右眼视图矩阵都对应 yaw +30°、pitch +15°、roll +10°，随后检查回正和清除模拟输入后保持最后姿态。结果和页面断言分别写到 `build/emulator-tests/results.txt` 和 `build/emulator-tests/webxr-page.log`。

手动测试时，在手机端 XR Desk 已打开的情况下发送以下命令。角度单位为弧度，按 WebXR 的 +Y、+X、+Z 轴应用 yaw、pitch、roll。回正以当前姿态为零点。

```bash
adb -s emulator-5554 shell am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd head --ef yaw 0.5235988 --ef pitch 0.2617994 --ef roll 0.17453293
adb -s emulator-5554 shell am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd recenter
adb -s emulator-5554 shell am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd head_clear
```

清除模拟输入后优先读取 USB IMU；无有效 USB 样本时保持最后的有效姿态，尚无样本时保持正前方。USB 读取只在浏览器可见时运行，协议解析、静止零偏估计和重力校正来自两个 Android 应用共用的 Runtime。真机权限、重连与传感器轴向留待 M4b 验证。

## Air 3s 自动 SBS 切换

在 Air 3s 正常显示模式下打开 XR Desk，在眼镜抽屉点击「VR 浏览器」。等眼镜恢复画面后，确认手机显示触控板，眼镜两眼显示同一网页。移动触控板光标、打开详情链接并滚动，确认两眼光标和页面位置一致。

点 Enter VR 进入双目场景，点 Exit VR 回网页。这两步期间眼镜继续使用 SBS。用三指上滑或手机端「打开桌面」返回 Desk，确认眼镜恢复进入浏览器之前的模式。可通过 `adb shell dumpsys activity activities` 检查手机的 Display #0 和眼镜副屏上的前台 Activity，通过 `adb shell dumpsys display` 检查 Air 3s 的输出尺寸。

## 固定 SBS

`XRDESK_FIXED_SBS_ONLY=true bash tests/emulator.sh` 在专用 AVD 上运行固定 SBS 回归。测试通过主机 ADB 启动与日常使用相同的 shell 助手。助手创建受信任的虚拟显示。桌面和普通应用在 1920×1080 虚拟显示上渲染，Runtime 在 GPU 上将同一帧输出到左右眼。浏览器使用 3840×1080 虚拟显示，普通浏览将左眼整帧复制到右眼，WebXR 使用完整画布分别渲染两眼。交接时保持同一个实体模拟副屏，并保留上一张已输出的画面。

回归覆盖普通应用启动与点击、Desk 与浏览器切换、WebXR 进入和退出，以及关闭 Desk 后释放虚拟显示和退出助手。实体模拟副屏录制为 `build/emulator-tests/fixed-sbs-switches.webm`。日常使用可在 XR Desk 的「设置 → 无线 ADB」中开启「固定 SBS（试验）」。重新连接眼镜时沿用副屏返回的已有配对。固定 SBS 默认关闭。

使用 FFmpeg 和 Python Pillow 检查录制中左右眼是否出现黑帧。

```bash
python3 tests/fixed-sbs-frames.py build/emulator-tests/fixed-sbs-switches.webm
```

## 在线 360° 视频基准

真机连接 Air 3s 后，在「VR 浏览器」打开「360° Video Benchmark」，点「Play in VR」。页面先下载 A-Frame 公开示例里的 City 360，再开始测试，避免把 CDN 缓冲计入渲染帧率。素材为单目等距柱状全景，转头可环视。点 Exit VR 返回基准页面。

用 `adb logcat -s XRDeskWebXR CCodec MediaCodec` 查看 WebGL 渲染器、实际打开的视频解码器、视频尺寸、解码帧及掉帧计数和 XR 帧率。日志每隔约八秒输出一组播放指标。

## VR 浏览器网址和历史

用触控板点眼镜上方的地址栏，再点手机上的「输入」。输入 HTTPS 网址或域名后点「完成」。工具栏两端提供前进、后退和回正。回正把当前头部朝向设为 VR 的正前方。

外部 HTTPS 网页以双眼平面预览显示。内置 WebXR 场景和 360° 基准继续使用自己的双目渲染和头部姿态。模拟器可用 `XRDESK_IMU_CHECKS=true bash tests/emulator.sh` 检查前进、后退和回正。

浏览器首次打开 Google，工具栏的「首页」回到 Google，「刷新」重新加载当前页。内置 WebXR 入口仍可通过地址栏打开 `https://xrdesk.local/`。浏览器默认使用桌面 UA，可用 `XRDESK_BROWSER_DEFAULTS=true bash tests/emulator.sh` 验证 Google 首页、页面内的 UA 断言和刷新。

点工具栏的空心星收藏当前页。收藏栏会显示保存的页面，点名称打开，点旁边的「×」删除。收藏保存在本机。用 `XRDESK_BOOKMARK_CHECKS=true bash tests/emulator.sh` 验证添加、跳转、重启后保留及删除。

点「历史」可打开最近访问的 50 个网址。记录保存在本机，点条目打开页面，点「清空」删除列表。用 `XRDESK_BROWSER_FEATURE=history bash tests/emulator.sh` 验证顺序、重启恢复、跳转和清空，副屏截图为 `build/emulator-tests/browser-history.png`。

用标签栏的「+」新建标签，点标题切换，点「×」关闭。最多同时打开三个标签，各自保留页面和前进／后退状态。用 `XRDESK_BROWSER_FEATURE=tabs bash tests/emulator.sh` 验证，截图为 `build/emulator-tests/browser-tabs.png`。

点「查找」，再点搜索框并用手机「输入」键入关键词。网页高亮匹配项，用箭头跳转。用 `XRDESK_BROWSER_FEATURE=find bash tests/emulator.sh` 验证，截图为 `build/emulator-tests/browser-find.png`。

工具栏的「−」和「+」缩放页面，点中间的百分比重置。用 `XRDESK_BROWSER_FEATURE=zoom bash tests/emulator.sh` 验证，截图为 `build/emulator-tests/browser-zoom.png`。

```bash
XRDESK_BROWSER_ONLY=true bash tests/emulator.sh
XRDESK_BROWSER_ONLY=true XRDESK_BROWSER_WIDTH=3840 bash tests/emulator.sh
```

浏览器专项检查有效网址、无效网址提示、历史按钮状态、Enter VR 和 Exit VR，以及从浏览器返回 Desk。截图分别写到 `build/emulator-tests/webxr-browser-ui-1920.png` 和 `build/emulator-tests/webxr-browser-ui-3840.png`。第二条命令用 3840×1080 副屏模拟眼镜 SBS 的平面界面。

## 手机端文字输入

Android 14 及以上的 XR Desk 支持外接键盘候选预览。启用 XR Desk Input，连接眼镜和 USB 或蓝牙字母键盘，选用支持实体键盘中文输入的输入法，在眼镜上的应用中聚焦非密码输入框。建议关闭系统的「使用实体键盘时显示虚拟键盘」。若输入法在手机显示候选，眼镜下方会同步显示输入法窗口顶部最多 64 dp，约每 350 毫秒刷新。使用输入法原有快捷键选词。自绘悬浮窗、候选不在顶部、禁止截取的输入法和未公开编辑焦点的应用可能无法正常预览。

在专用 AVD 中运行以下专项测试，需要 Python 3 和 Pillow。

```bash
XRDESK_CANDIDATES_ONLY=true bash tests/emulator.sh
```

脚本临时安装测试输入法，用 Android uinput 模拟 USB 字母键盘，输入 n、i 后比对手机和眼镜的候选行，按 1 检查「你」写入原输入框及候选消失。截图在 `build/emulator-tests/candidates/`。结束时恢复原输入法和实体键盘显示设置。测试输入法仅提供固定候选，不打包进 Desk。

在眼镜上点网页文本框、浏览器地址栏或 Android 应用中的文本框，定位光标并点亮手机端的「输入」。再点「输入」向系统请求键盘。文字通过目标应用的系统输入连接直接进入原编辑器，光标位置和选区由原编辑器管理。

XR Desk 设置末尾的「文字输入 → 自动弹出手机键盘」默认关闭。开启后，Desk 允许眼镜中的 Android 应用自行请求手机键盘，无需先点「输入」，也不要求应用公开可编辑节点。键盘是否弹出由目标应用和系统决定。双指返回优先收起手机键盘。开关对所有 Desk 应用统一生效，重启后保留，不按应用记录。独立 VR 浏览器保持原有输入流程。

手动模式下，原生应用需要公开可编辑焦点，已选中的文字需要支持 Android 的选区操作。键盘显示时用触控板两指轻点可收起，原字段继续保留焦点。

```bash
XRDESK_INPUT_ONLY=true bash tests/emulator.sh
```

专项覆盖独立任务里的原生 EditText、地址栏、内置网页和 B 站网页版搜索。测试等收到本次键盘的 `onShown`，并确认原编辑器的输入连接已激活后再按键。单键在 1.5 秒内未生效且原文字未变时重试一次。测试临时让副屏编辑器使用手机屏上的 LatinIME，完成后恢复原显示策略。报告、键盘截图和窗口日志写在 `build/emulator-tests/`。B 站原生应用和中文选词留到真机复测。

## 工作区卡片与浏览器恢复

在专用 XRDesk_API34 模拟器上运行以下专项。脚本在每组测试开始前清除模拟器中的浏览器标签快照和 Desk 卡片元数据，同一组内跨进程保留。

```bash
XRDESK_BACK_HELPER_ONLY=true bash tests/emulator.sh
XRDESK_BROWSER_FEATURE=workspace-switch bash tests/emulator.sh
XRDESK_BROWSER_FEATURE=workspace-recovery bash tests/emulator.sh
XRDESK_BROWSER_FEATURE=workspace-video bash tests/emulator.sh
XRDESK_FIXED_SBS_ONLY=true bash tests/emulator.sh
```

- 助手专项对同一 singleTask 入口分别验证 Desk 新建后直接关闭、手机迁入后仅移出卡片，并检查手动移出后隐藏、同包两个文档任务的发现和按 ID 切换。
- workspace-switch 通过工作区卡片往返十次并检查表单和 WebXR 会话。
- workspace-recovery 保存三个不同标签，强停两端并重建模拟副屏。验证运行中拔插屏幕、浏览器未提前启动、点击卡片恢复当前标签和每个网址、关闭标签与移出卡片后的重启行为，以及快照损坏时的首页回退。
- workspace-video 需要网络访问内置 VR180 样片，检查暂停位置和手机播放控件。
- 固定 SBS 回归同时检查专用浏览器虚拟屏释放后仍能从卡片恢复网页。

### 小米真机启动确认回归

在小米手机连接眼镜、启用固定 SBS 并连接助手后，从 Desk 打开需要互相启动确认的应用（例如 Termius）。保留系统弹窗至少 10 秒，确认眼镜画面已显示弹窗、光标可移动且不会自动回到抽屉。用户自行选择允许或取消，检查前者恢复应用并生成一张卡片，后者可回到桌面。用 `adb logcat -s XRDesk` 对照 `Launch confirmation visible`、`Launch confirmation dismissed` 和 `workspace active`。原生 Android 模拟器不提供小米的互相启动确认界面。

## 音频输出

运行 `XRDESK_BROWSER_FEATURE=audio-output bash tests/emulator.sh`，检查 Desk 和浏览器公共设置的音频输出分组、刷新、系统入口，以及离开设置后控件隐藏。API 34 模拟器覆盖系统入口路径。

运行 `XRDESK_BROWSER_FEATURE=volume-hud bash tests/emulator.sh`，在模拟器播放静音音轨时发送手机音量键，检查桌面和浏览器副屏反馈。截图保存在 `build/emulator-tests/browser-volume-{desk,browser}.png`。 加上 `XRDESK_FIXED_SBS_ONLY=true` 可检查固定 SBS 输出的音量提示和自动隐藏，截图为 `browser-volume-stereo.png`。

真机直切验证使用 Android 15 及以上主用户，保持无线 ADB 助手、眼镜和蓝牙耳机连接。打开「设置 → 音频输出」，点选眼镜和耳机，核对当前输出标识与 `adb shell dumpsys audio` 中 STREAM_MUSIC 的 Devices。断开、重连耳机时检查列表刷新且应用不自动切换。音量以系统各设备原有值为准。

## 陀螺仪鼠标

运行 `XRDESK_GYRO_ONLY=true bash tests/emulator.sh`。检查手机顶部指向、翻腕稳定性、倾斜复位后垂直抬起、四向转动、复位后的静止位置、单指连续轻点、横纵滚动、双指长按后按姿态拖动和长按返回、设置页圆盘预览、返回触控板后的新原点和重启后的模式与手势绑定。设置截图写入 `build/emulator-tests/phone-gyro-settings.png`。模拟器注入固定姿态，真机传感器漂移需要另行验证。

## Runtime 手势

运行 `XRDESK_BINDINGS_ONLY=true bash tests/emulator.sh` 检查多个手势绑定同一动作、滚动轴拆分提示、拖动、工作区切换、重启和恢复默认。运行 `XRDESK_BROWSER_FEATURE=gestures bash tests/emulator.sh` 检查独立浏览器的滚动及跨进程手势配置刷新。

## 眼镜头部追踪

运行 `bash tests/head-tracking.sh` 进行离线传感器检查。运行 `XRDESK_BROWSER_FEATURE=head-settings bash tests/emulator.sh` 验证两端共享磁场辅助开关，以及无 USB 姿态时禁用回正。模拟姿态只验证 WebXR 接入，不验证真实硬件漂移。

## 眼镜显示大小

运行 `XRDESK_FIXED_SBS_ONLY=true XRDESK_BROWSER_FEATURE=display-scale bash tests/emulator.sh`，检查 Desk 预览和应用 125%、浏览器继承和恢复默认、虚拟显示 ID 保留以及手机和实体输出密度不变。
