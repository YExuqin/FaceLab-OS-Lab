# 需求与验收对应

来源：《操作系统》综合实验要求，2026年秋季学期，共6页。个人工程：骆思奇，222024335032039。

| 要求 | 工程位置 | 验证方式 |
|---|---|---|
| 前摄、权限、旋转、镜像、生命周期 | ui/MainActivity、camera/FrameConverter、ui/FaceOverlay | 真机前摄与旋转测试 |
| SCRFD 检测、5点、筛选、NMS | model/FaceEngine、core/Geometry | ONNX主机检查、几何单元测试、真机画框 |
| EdgeFace 对齐与特征匹配 | model/FaceEngine、core/Geometry、storage/TemplateStore | 模型转换一致性、余弦/对齐测试、同意后注册 |
| MiniFASNetV2 活体、连续帧稳定 | model/FaceEngine、core/LiveWindow | 模型转换一致性；真人/纸张/屏幕的真机教学测试 |
| 双进程、Binder、断连与恢复 | ipc/InferenceService、ipc/InferenceClient | 进程PID、请求ID、杀服务与超时 |
| 单进程对照 | ipc/InferenceClient 本地后端 | 同一测试集、同一设备多次运行 |
| UI/分析/AI线程分工 | ui/MainActivity、ipc/* | 日志中的线程名与TID，Perfetto |
| Semaphore及异常释放 | core/AdmissionGate、ipc/InferenceClient | 许可守恒单元测试、超时/断连/取消路径 |
| 背压、线程配置与阶段时延 | core/RunConfig、telemetry/EventLog、ui/MainActivity | 配置切换、JSONL原始事件与统计工具 |
| I/O分层事件链 | docs/architecture.md、telemetry/EventLog | 采集至显示事件，系统Trace |
| 模型/系统优化对照 | EdgeFace FP32/INT8；SCRFD 640/320；在途1/8 | 主机转换差异、真机重复测试；不预设加速 |
| APK、工程、报告、PPT与历史 | 根目录、docs、evidence | 构建、安装、源代码与提交记录 |

只有实际执行产生的记录才计为实测。电脑端模型一致性、构建和单元测试不能替代真机前摄、活体场景与系统调度验收。
