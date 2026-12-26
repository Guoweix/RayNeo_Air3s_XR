# XR Runtime 接入与进程边界

Desk 的 `com.xrdesk:runtime` 进程运行 XrRuntimeService、RuntimeOutputActivity 和光标设置服务。构建脚本只向 Desk 编入 runtime/host 与雷鸟驱动。浏览器使用 runtime/src 和 runtime/aidl，使用同一签名，声明 XR_RUNTIME 权限并在 queries 中声明 com.xrdesk。

眼镜驱动按厂商组织并随 Desk 集成。每个驱动均提供 SBS 模式切换和 IMU 头部追踪。当前雷鸟路径已接入[设备接口](RUNTIME-DEVICES.md)，客户端继续使用协议 v7。

## 客户端生命周期

从手机控制 Activity 创建 RuntimeClient，传入 Listener。在 target 回调中按显示 ID 附着内容。负数意味着目标暂时不可用，应暂停渲染。合成会话按 outputGeneration 重新获取 Surface，释放旧引用。结束会话调用 close。宿主完成异步显示模式恢复后解除绑定。

协议版本为 7，升级时一起安装两个 APK。旧版宿主与新版客户端无法协商时，客户端报告版本错误。普通进程死亡由 Android 的服务绑定重建连接。整包强停和厂商后台启动限制可能要求用户重新打开 Desk。

## 配置与输入

光标配置由 PointerSettingsProvider 串行写入。每个安装包首次连接时从 phone-pointer 逐字段导入旧值，时间相同保留首次导入值。用户在新版本中显式写入的字段优先于后续导入。前台客户端注册 ContentObserver，暂停时注销。

两个手机面板创建 GlobalSettings，在 Activity 恢复和暂停时调用 resume 和 pause。它负责系统设置授权、无线 ADB、音频输出、光标、眼镜显示、眼镜头部追踪和手势七组控件及其交互。应用通过 appendSettingsGroup 追加专属设置，并在输入模式切换时更新自己的触控处理。

Runtime 宿主模块的 RecoveryProvider 在 Desk 主进程中通过同签名接口提供配对、助手偏好和无障碍状态，沿用原配置文件。查询设置无需创建工作区。固定 SBS 使用 Desk 会话提供的显示助手。

音频输出通过 GlobalSettings 的同签名接口访问已有助手。Android 15 及以上主用户可通过 MediaRouter2 的系统控制器列出当前路由和允许转移的本地路由。切换时重新核对系统列表，只调用一次 transferTo。设备变化仅刷新界面，不保存输出偏好或调整音量。助手不可用时提供 Android 系统选择器或声音设置。

## 模拟器

使用 tests/runtime-emulator.sh 验证唯一宿主、宿主进程重启以及副屏热插拔。固定 SBS 的 PixelCopy 测试从宿主取得输出 Surface，接口限制为模拟器中拥有有效会话的 Desk UID。

## 手机手势

Desk 和 VR 浏览器都创建 Runtime 的 Touchpad，并实现 InputActions.Target。GestureRecognizer 在手机 UI 线程识别一次性动作和连续动作，使用本地配置快照。滑动提交前支持工作区预览，滚动锁定起始光标与主轴，陀螺仪拖动跟随手机指向。模式切换、断开和暂停时取消当前操作。

PointerSettingsProvider 在 Runtime 宿主内管理两种配置。通过同签名接口读取、绑定和恢复当前模式默认设置，GestureBindings.URI 通知客户端更新。首次读取将原始手势文件迁入独立的 v2 文件。新版本需要同步更新两个 APK，旧接口仅提供旧版配置的只读视图。

## 眼镜磁力计实验

使用已授权的测试机，先执行 `adb -s "$PHONE" shell setprop log.tag.XRDeskMag D`，再启动一次新的眼镜追踪会话。先保持静止至少 3 秒，再分别做两组水平和俯仰转动。仅在诊断启用时，每个新 USB 数据流最多记录 120 秒，间隔至少 20 毫秒。用 `adb -s "$PHONE" logcat -d -v raw -s XRDeskMag:D > /tmp/mag.txt` 保存单个完整数据流。测试后用 `adb -s "$PHONE" shell 'setprop log.tag.XRDeskMag ""'` 恢复原先未设置的日志等级。不要提交个人传感器记录。

回放需要 JDK、NumPy 和 SciPy。示例命令为 `python3 tests/magnetic-replay.py /tmp/mag.txt --window 72 81 92`，三个秒数分别为校准开始、校准结束和独立验证结束，按实际动作时间选择。校准段需要多个旋转轴。脚本用降采样数据回放六轴融合，比较相对航向一致性，并从校准结束到记录末尾模拟正反向漂移。两种传感器的差值不能代表真实航向误差。实验不改变实时输出，也不把单副眼镜的磁场偏置作为通用常量。

## 实时眼镜追踪

Runtime 的 HeadImuFusion 使用 VQF 的六轴姿态更新和运动、静止零偏估计。ImuClock 在每 250 毫秒的观测窗口内核对硬件 tick 与主机时钟，频率接近 10 kHz 时使用无符号计数差。时间间隔达到 100 毫秒时跳过积分，重置静止判断和磁场学习。输出时间仍使用 Android 单调时钟。

MagneticHeading 是独立的相对航向校正层。每次连接重新学习，先试原始数据，再检查候选轴向和三轴固定偏置。前 180 个低频样本估计参数，后 100 个验证，缺少多轴旋转、残差过大或水平磁场过弱时保持六轴。验证后仍检查磁场强度、垂直分量和航向差，校正速度限制为每秒 0.08°。连续异常 10 秒后重新学习。此方法无法识别所有方向变化的外部磁场，也不能保证消除漂移。

在 Desk 或浏览器「设置 → 眼镜头部追踪」查看当前状态。两端共享自动磁场辅助开关。关闭辅助、重新学习或临时失去磁场参考时保留已应用的角度，避免跳变。姿态回正只改变当前会话的观察原点。

运行 `bash tests/head-tracking.sh` 检查时间回绕、错误时基、静止零偏、慢转、两种坐标轴、磁场干扰与回退。上节 Python 脚本用于独立分析，模拟校正参数不等同于实时实现。

## 眼镜显示

Desk 和 VR 浏览器共用「设置 → 眼镜显示」。拖动滑块只预览文字大小，点「应用缩放」后更新固定 SBS 的桌面和浏览器虚拟屏。选择「恢复默认」后再应用可恢复 100%（160 dpi）。未连接时保留设置。普通直连模式仍使用系统外屏密度。

Runtime 通过 PointerSettingsProvider 保存百分比，由显示助手对原有 VirtualDisplay 调用 resize，保持像素尺寸和任务所在的显示器。Android 可能重建第三方应用界面。浏览器重排工具栏并保留 WebView。网页独立缩放和沉浸视频视角继续由浏览器控制。
