# FaceLab Android 端侧人脸综合实验

原生 Android 工程，完成前置摄像头采集、SCRFD 人脸检测、EdgeFace-XXS 特征提取、本地模板匹配和 MiniFASNetV2 活体分类。工程同时包含独立 `:ai` 服务、Messenger/Binder 通信、单进程对照、线程配置、Semaphore 限流、原始事件记录与统计脚本。

FaceLab 已完成 Android 15 模拟器实际运行、识别、身份、实验三页界面、注册删除、页面与生命周期、服务故障恢复和七配置三轮测量。当前演示版为1.3.1，性能记录对应1.2.0。`evidence/emulator/` 保存原始事件、截图、系统 Trace 和统计；`evidence/host/` 保存电脑模型预检。实体手机的真人、打印、屏幕攻击与手机性能按课程要求另行验收。

本机可双击交付目录的 `打开安卓演示.cmd` 打开实际 Android 窗口。详细环境和复现方法见 [模拟器运行说明](docs/EMULATOR.md)。

新版实际界面与11项交互检查位于 `evidence/mobile-v1.3.0/`。

## 快速使用

优先安装交付目录 `FaceLab-debug.apk`。应用最低要求 Android 8.0 / API 26，设备需具备前置摄像头。允许摄像头权限后，保持单张正面人脸。首次加载模型需要短暂等待。

点击“录入当前人脸”后输入名称并勾选本人同意。“身份”页显示本机模板并提供删除确认；相机右上角可显示或隐藏五点。“实验”页的“查看线程与 IPC”展开完整计数。

注册时必须勾选本人同意。连续5个结果中至少4个活体分数通过，并且当前帧也通过，才允许注册和显示身份。默认活体阈值0.80、身份余弦阈值0.65均是可调教学初值，尚未经过该手机的误接受/误拒绝校准。

“实验”页可切换单/双进程、ORT线程1/2/4、在途1/2/8、SCRFD输入320/640及EdgeFace FP32/动态INT8。应用配置后重新加载模型。该页显示PID、线程名、许可、在途任务、处理/丢帧计数、IPC估计时延、阶段耗时和最近60帧时延。

## 构建

实际工程版本：Java 17，Android Gradle Plugin 8.7.3，Gradle 8.9，compile/target SDK 35，CameraX 1.4.1，ONNX Runtime Android 1.22.0，CPU执行后端。原生界面使用Java，符合任务允许的Java开发路线。

在Android Studio中打开本目录，设置Gradle JDK为17，安装Android SDK Platform 35。Windows建议将工程放在英文短路径，例如 `C:\FaceLab`，避免JDK 17的测试进程在中文路径下出现类加载问题。

模型已经随本地交付工程和APK提供。若通过Git重新检出源代码，则先运行下面的模型准备步骤。模型文件不加入Git历史，来源与哈希记录在 `models-manifest.json`。

在工程根目录运行：

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug assembleDebugAndroidTest
```

macOS/Linux解压后先运行 `chmod +x gradlew`，再使用 `./gradlew`。设置 `ANDROID_HOME` 或由Android Studio生成 `local.properties`。输出在 `app/build/outputs/apk/debug/app-debug.apk`。首次构建需要联网获取SDK和Maven依赖；安装后的App没有网络权限，三模型推理完全离线。

Gradle发行包SHA-256固定为 `d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab`。若所在网络无法连接Gradle的大文件重定向，可从可信镜像下载同版本ZIP，核对这一哈希后配置本地Gradle 8.9。不要关闭TLS证书检查。

## 模型获取与转换

使用独立Python环境，建议Python 3.11、PyTorch 2.7.1及匹配的torchvision 0.22.1。电脑本次导出使用Python 3.9、同一PyTorch版本和ORT 1.19.2，Android使用ORT 1.22.0，ONNX固定opset 17。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install torch==2.7.1 torchvision==0.22.1
.\.venv\Scripts\python.exe -m pip install -r tools/requirements-models.txt
.\.venv\Scripts\python.exe tools/prepare_models.py
```

`prepare_models.py`从模型作者的公开仓库获取权重，在CPU上导出ONNX，对照PyTorch结果并做真实ONNX推理检查，然后生成MatMul/Gemm动态INT8变体。SCRFD由官方buffalo_sc模型包提取。下载缓存位于 `tools/.cache/`，不是提交材料。

| 模型 | 输入 | 预处理及输出 |
|---|---|---|
| SCRFD-500M-KPS | 320或640方形NCHW | RGB，(pixel−127.5)/128，左上对齐补黑，stride 8/16/32各2锚点，9个输出，NMS 0.4 |
| EdgeFace-XXS | 112×112 NCHW | 五点最小二乘相似变换对齐，RGB，(pixel−127.5)/127.5，512维L2归一化特征 |
| MiniFASNetV2 | 80×80 NCHW | 原图人脸框2.7倍上下文裁剪，BGR，float 0–255，softmax第1类为真人 |

App先检测、裁剪/对齐，再计算活体和识别特征。为保证对照测试可比较，每个单脸帧都运行两者；界面仅在活体稳定通过后显示身份。图像由CameraX转成方向正确的JPEG，通过Binder传输，单帧限制400 KB。该实现减少传输分辨率，但JPEG编解码仍有开销，日志明确区分阶段。

## 结构与源码入口

- `ui/MainActivity.java`：权限、生命周期、CameraX绑定、注册/删除、实验配置和展示。
- `camera/FrameConverter.java`：RGBA行跨度/像素跨度处理、ViewPort裁剪、旋转和JPEG。
- `model/FaceEngine.java`：三模型真实推理、SCRFD解码、5点对齐、PAD与特征。
- `ipc/InferenceService.java`：在manifest声明的独立`:ai`进程中加载和推理。
- `ipc/InferenceClient.java`：本地/远程后端、请求ID、超时、断连、重连、结果归还。
- `core/AdmissionGate.java`：普通Java线程级Semaphore及幂等许可归还。
- `telemetry/EventLog.java`：有界异步JSONL日志、PID/TID、内存及CPU采样。
- `storage/TemplateStore.java`：Android Keystore AES-GCM、AtomicFile、重复注册与删除。

## 验证与实验

`app/src/test/` 是纯Java关键逻辑测试，覆盖许可守恒、异常和重复归还、NMS、几何对齐、特征和活体连续帧判定。`app/src/androidTest/` 的8项测试已在Android模拟器执行通过，覆盖模型、Binder、异常后许可恢复、加密模板、公开图片和RGBA转换。完整记录在 `evidence/emulator/android-tests.txt`。

```powershell
python -m unittest discover -s tools -p test_analysis.py -v
python tools/host_preflight.py
```

后一个命令只生成电脑CPU数值输入微基准，不能当成摄像头FPS、手机延迟或人脸准确率。

有真机后，先在系统页按场景分别记录30秒，每个主要配置重复至少3次。完整协议见 `docs/experiment-protocol.md`。调试APK允许通过ADB读取自己的日志：

```powershell
adb install -r ../FaceLab-debug.apk
python tools/collect_device.py --output evidence/device --trace-seconds 30
python tools/analyze_events.py evidence/device --output evidence/device-summary.json
```

统计工具拒绝将未完成的记录作为完整实验，保留样本数、平均值、P50/P95及各次重复结果。默认日志不保存姓名、人脸照片或特征向量。模板仅在应用私有存储中加密保存，关闭备份，删除操作可在App中完成。

## 运行边界

普通Semaphore只在主进程内部管理许可。跨进程工作通过Binder协议协调，服务另有最多8项的有界队列。队列8是故意保留的排队对照，并非无限制生产模式。CameraX内部覆盖掉而未交付分析器的帧无法由应用精确计数。

活体连续帧投票在无脸、多脸、超过1.5秒或人脸框明显变化时重置。该模型是单目RGB教学PAD，设备、光照和攻击材质会影响分数，不承担认证用途。模拟器 CPU 与 PSS 数据位于 `evidence/emulator/`，真机功耗及场景误判率另按实体设备数据记录。

## 来源与许可

见 `THIRD_PARTY_NOTICES.md` 和 `licenses/`。模型用于非商业课程研究：InsightFace模型仅限非商业研究，EdgeFace权重按CC BY-NC-SA 4.0使用，MiniFASNet相关工程按Apache 2.0。EdgeFace推理代码的BSD许可与权重许可分别保留。量化ONNX文件标明由官方FP32权重转换。

本地 Git 记录工程实现、模拟器调试、测试与材料修订。后续学习及实体手机实验可继续提交。

## 版本与性能记录

v1.2.1 修复了30条稠密特征重载时超出旧文件大小限制的问题，读取上限为512 KiB，8项Android测试全部通过。21次性能对照和Perfetto记录对应 v1.2.0，其原APK保存在交付目录的 `验证工具/FaceLab-性能记录版本1.2.0.apk`。v1.2.0与v1.2.1的对应关系见 `evidence/emulator/version-map.json`。v1.3.0重新设计移动端界面，模型和原生库不变，单独的交互验证与版本映射在 `evidence/mobile-v1.3.0/`；旧性能数字不作为新版性能复测。正常演示使用根目录的最新 `FaceLab-debug.apk`。

当前1.3.1仅更新蓝白配色和应用图标。新配色的实际运行截图、差异检查及构建结果在 `evidence/mobile-v1.3.1/`，功能与性能验证保留原版本归属。
