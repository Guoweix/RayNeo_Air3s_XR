# XR Runtime 接入与进程边界

Desk 的 `com.xrdesk:runtime` 进程运行 XrRuntimeService、RuntimeOutputActivity 和光标设置服务。构建脚本只向 Desk 编入 runtime/host 与雷鸟驱动。浏览器使用 runtime/src 和 runtime/aidl，使用同一签名，声明 XR_RUNTIME 权限并在 queries 中声明 com.xrdesk。

## 客户端生命周期

从手机控制 Activity 创建 RuntimeClient，传入 Listener。在 target 回调中按显示 ID 附着内容。负数意味着目标暂时不可用，应暂停渲染。合成会话按 outputGeneration 重新获取 Surface，释放旧引用。结束会话调用 close。宿主完成异步显示模式恢复后解除绑定。

协议版本为 7，升级时一起安装两个 APK。旧版宿主与新版客户端无法协商时，客户端报告版本错误。普通进程死亡由 Android 的服务绑定重建连接。整包强停和厂商后台启动限制可能要求用户重新打开 Desk。

## 配置与输入

光标配置由 PointerSettingsProvider 串行写入。每个安装包首次连接时从 phone-pointer 逐字段导入旧值，时间相同保留首次导入值。用户在新版本中显式写入的字段优先于后续导入。前台客户端注册 ContentObserver，暂停时注销。

两个手机面板创建 GlobalSettings，在 Activity 恢复和暂停时调用 resume 和 pause。它负责系统设置授权、无线 ADB、音频输出、光标和手势五组控件及其交互。应用通过 appendSettingsGroup 追加专属设置，并在输入模式切换时更新自己的触控处理。

Runtime 宿主模块的 RecoveryProvider 在 Desk 主进程中通过同签名接口提供手势配置、配对、助手偏好和无障碍状态，沿用原配置文件。查询设置无需创建工作区。浏览器保留自己的输入分发，固定 SBS 使用 Desk 会话提供的显示助手。

音频输出通过 GlobalSettings 的同签名接口访问已有助手。Android 15 及以上主用户可通过 MediaRouter2 的系统控制器列出当前路由和允许转移的本地路由。切换时重新核对系统列表，只调用一次 transferTo。设备变化仅刷新界面，不保存输出偏好或调整音量。助手不可用时提供 Android 系统选择器或声音设置。

## 模拟器

使用 tests/runtime-emulator.sh 验证唯一宿主、宿主进程重启以及副屏热插拔。固定 SBS 的 PixelCopy 测试从宿主取得输出 Surface，接口限制为模拟器中拥有有效会话的 Desk UID。
