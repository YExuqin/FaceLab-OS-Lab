# Android 模拟运行与测试

FaceLab 使用原生 Android 工程。电脑已配置官方 Android Emulator 37.2.13、AOSP API 35 x86_64 系统镜像，以及名为 `FaceLab_API35` 的虚拟设备。HBuilderX 可以连接 ADB 已识别的设备，工程本身使用 Gradle 构建。

在本机运行交付目录的 `打开安卓演示.cmd`，脚本会打开可交互的 Android 窗口、安装同目录的 APK，并进入 FaceLab。默认前置摄像头回放 MiniVision 的公开测试样例，不会启用电脑摄像头。需要验证真实相机和 PAD 场景时，再连接 Android 手机安装相同 APK。

## 当前运行环境

- Android 15 / API 35，x86_64，4 个虚拟 CPU、4096 MB 内存。
- Pixel 6 配置，1080×2400 屏幕，SwiftShader 图形后端，WHPX 加速。
- CameraX 1.4.1，ONNX Runtime Android 1.22.0，CPU 推理。
- 公开样例 `image_T1.jpg` 用于固定摄像头回放；`image_F1.jpg` 用于 Android 模型接口对照。来源与哈希在 `app/src/androidTest/assets/fixtures/provenance.json`。

本机 SDK 位于工作区 `work/os-comprehensive/toolchain/android-sdk`，AVD 位于 `work/os-comprehensive/mobile-validation/avd`。快捷脚本记录了当前本机路径；其他电脑应先安装 Android SDK，并设置 `ANDROID_HOME` 和 `ANDROID_AVD_HOME`，或在 Android Studio 中创建对应 AVD。

## 两类实际测试

Android 原生测试安装业务 APK 与 `app-debug-androidTest.apk`，运行：

```powershell
adb -s emulator-5554 shell am instrument -w -r edu.swu.facelab.test/androidx.test.runner.AndroidJUnitRunner
```

当前1.4.0的8项Android测试覆盖五个 ONNX 资产执行（含2.7倍与4.0倍两路活体模型）、Messenger 独立服务进程、错误 JPEG 后许可恢复、RGBA 通道和步长、分阶段转换计时、模板加密/删除/篡改拒绝，以及公开图片的完整检测、两路PAD和特征流水线。

外部 UI 工具位于 `ui-driver` 模块。它是独立测试 APK，使用 Android 框架 `UiAutomation` 操作正在运行的 FaceLab，不会像每次重新启动目标测试进程那样改变应用状态。正式使用只需安装业务 APK。

```powershell
adb -s emulator-5554 install -r ui-driver-debug.apk
adb -s emulator-5554 shell am instrument -w -r -e op dump edu.swu.facelab.driver/.UiDriver
```

界面检查包括启动后立即切系统页、注册同意检查、测试标签注册与匹配、后台返回、横屏布局、AI 服务故障恢复、删除后重启。新版采用蓝白页面、蓝色主按钮和底部三入口。11项界面检查还覆盖键盘、系统返回、关键点开关和1.3倍字体。横屏将画面和结果并排显示，原始截图与结果位于 `evidence/mobile-v1.3.0/`。

## 对照实验

基准为 `dual_t2_q1_d320_fp32`。对照改变进程、ORT线程、在途上限、检测尺寸或 EdgeFace 量化。七配置分别记录三次30秒，每次重新启动并预热10秒，后两轮轮换配置顺序。场景标签使用 `emulator_replay`，不纳入真人/攻击误判率统计。

结果保存在 `evidence/emulator/`。`matrix/events/` 是逐帧原始数据，`matrix/runs.json` 是运行清单，`matrix/protocol.json` 记录实际 APK 和输入哈希。`matrix-summary.json`、CSV 和报告图表均由 `tools/analyze_events.py` 重算。

```powershell
python tools/analyze_events.py evidence/emulator/matrix/events --output evidence/emulator/matrix-summary.json
```

CPU 以单核100%为单位，PSS按近似一秒时间桶汇总。P50/P95先在每轮计算，再对三轮汇总。应用丢帧率不含 CameraX 内部覆盖的未交付帧。公开图片回放只验证软件及该虚拟环境的运行性能，实体手机 PAD、成像和温控实验单独完成。

## 系统跟踪

```powershell
python tools/collect_device.py --serial emulator-5554 --output evidence/device --trace-seconds 12
```

采集器通过本应用的 `run-as` 读取事件，不导出模板密文或特征。Perfetto 开启本应用的 Trace、调度和 Binder 事件。`trace-summary.json` 记录实际切片数量，`request-timeline.json` 通过请求编号配对一帧的应用事件。

启动脚本会将公开样例复制到ASCII临时路径并校验哈希，兼容本机模拟器相机后端的路径限制。性能数据对应的v1.2.0 APK保存在验证工具目录；如需重现旧版本，使用专用AVD和 `adb install -r -d` 安装。当前演示及交互验证使用v1.3.0。
