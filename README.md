# FaceLab · Android 端侧人脸综合实验

原生 Android 工程：前置摄像头采集 → SCRFD 人脸检测 → EdgeFace-XXS 特征匹配 → MiniFASNet 双模型活体判定。主进程与独立 `:ai` 推理进程通过 Messenger/Binder 通信，带 Semaphore 背压、线程配置与原始事件记录。

## 成员分工

| 成员 | GitHub | 承担部分 |
|---|---|---|
| 骆思奇 | luoqi647-create | 前期框架：三模型导出、检测/识别/活体流水线、双进程 IPC、Semaphore 限流、性能矩阵、初版界面（历史中 `Codex` 为他当时的本地 git 身份） |
| 方磊（YExuqin） | YExuqin | 测试与完善：活体双模型集成、质量门与判决聚合、YUV/分辨率优化、登录门与界面、真机实验与文档 |

界面借鉴了知名 App 的浅色卡片与悬浮导航风格，仅作视觉参考。

## 快速使用

- 手机直接装 [FaceLab 1.4.0 调试版 APK](https://github.com/YExuqin/FaceLab-OS-Lab/releases/tag/v1.4.0)（模型已内置，离线运行）；模拟器用 `x86_64` 变体或按下方步骤自行构建。要求 Android 8.0 / API 26 且具备前置摄像头。
- 入口是登录页：`admin / facelab2026`（演示口令，PBKDF2 本机校验，不是真实鉴权）。
- 识别页放正脸即出框与判定；「身份」页注册/删除模板；「实验」页改配置、看时延、录 30 秒数据。
- 自动化进入：`am start -n edu.swu.facelab/.ui.LoginActivity --ez admin_auto true`（仅 Debug 包生效）。

## 构建

```bash
export JAVA_HOME=<JDK 17>
./gradlew assembleDebug testDebugUnitTest
```

- AGP 8.7.3 / Gradle 8.9 / JDK 17 / compileSdk 35 / minSdk 26。
- 模型不进仓库：先运行 `python tools/prepare_models.py`，按 `models-manifest.json` 的 URL 与 SHA-256 下载并导出 4 个 ONNX。
- 调试包按 ABI 拆分：arm64-v8a ≈34 MB、x86_64 ≈37 MB、universal ≈88 MB；不拆分时每个包都要背 4 套 ONNX Runtime 原生库。

## 模型与活体

| 模型 | 输入 | 处理 |
|---|---|---|
| SCRFD-500M-KPS | 320/640 | RGB，(px−127.5)/128，NMS 0.4，输出人脸框与 5 点 |
| EdgeFace-XXS | 112×112 | 五点相似变换对齐，512 维 L2 归一化特征，余弦匹配 |
| MiniFASNetV2 | 80×80 | 人脸框 2.7 倍上下文裁剪，softmax 第 1 类为真人 |
| MiniFASNetV1SE | 80×80 | 同一人脸框 4.0 倍裁剪，与上者概率取平均 |

活体判定不逐帧独断：两路都要 ≥0.90 才判真人；任一路 <0.70 记一票矛盾证据，窗口多数票判攻击；进入攻击/真人立即生效，退出需连续 3 帧反向；人脸宽小于画面宽 13.3%、过糊或过暗过曝时判「无法判定」并给出原因。

## 证据与文档

- `evidence/device-pad/`：v1.4.0 真机画面（登录门、真人通过、攻击判定、身份模板、无法判定、实验页时延；另含一份阈值收紧前的误判样例）
- `evidence/emulator/`、`evidence/mobile-v1.3.x/`：模拟器原始事件、截图与系统 Trace
- `docs/`：架构、需求对照、实验协议、模拟器说明、报告源文件

## 已知限制

- 单张 RGB 的教学级 PAD：回放能否拦住取决于取景与分辨率；人脸占画面过大时 4.0 倍窗口会退化成与 2.7 倍同一张图，此时只剩单路证据。样本有限，结论仅适用于教学数据集。
- 分析流在部分机型上受 HAL 限制，改 YUV 后实测 720×960，再高的分辨率不可用。
- 应用不申请网络权限，全部离线推理；模板加密存于私有目录。

## 来源与许可

模型用于非商业课程研究：InsightFace（SCRFD）、EdgeFace（CC BY-NC-SA 4.0）、Silent-Face-Anti-Spoofing（Apache 2.0）。详见 `THIRD_PARTY_NOTICES.md` 与 `licenses/`。
