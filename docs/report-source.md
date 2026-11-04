# 一、实验目的

本综合实验实现Android前置摄像头人脸分析应用FaceLab，将人脸检测、身份特征提取及活体分类部署在本机，并通过真实的进程、线程、Binder通信和信号量控制组织推理任务。工程以可安装APK、完整Gradle源代码、模型获取转换脚本和原始测试记录交付。

本报告记录已完成的电脑端工作：三类模型转换与数值一致性检查、应用编译、关键逻辑测试、静态检查和主机CPU微基准。当前未接入Android实体手机，前摄交互、真人与攻击场景、手机性能及系统Trace均标为待真机验证。电脑端结果不能替代综合实验的最终现场验收。

实验目标是在模型接口正确的基础上，明确摄像头生产端、推理消费端与UI展示端的职责，比较单进程与双进程、不同推理线程数及不同在途上限，同时保留可追溯的阶段事件，供后续真机实验复现与答辩使用。

# 二、实验原理

## 端侧三模型流水线

SCRFD-500M-KPS对前摄图像进行人脸定位，输出边界框、置信度和5个关键点。程序按步长8、16、32解码每层2个锚点，筛选低置信度候选框，再进行阈值0.4的非极大值抑制。每帧最多返回10张人脸；只有单脸帧继续运行活体与识别。

识别模块使用EdgeFace-XXS。程序将5点关键点通过最小二乘相似变换对齐到112×112模板，输入模型取得512维特征，进行L2归一化后与本地模板比较。对两个已经归一化的向量x和y，余弦相似度等于它们的点积：

$$
s = x^T y
$$

相似度低于阈值时显示未知身份。默认0.65为教学初值，应在同一设备和独立校准子集上选择阈值，再固定阈值测量已知误拒绝与未知误接受。

活体模块使用专门的反欺骗模型MiniFASNetV2。它读取原始人脸框2.7倍的上下文裁剪，缩放至80×80，按BGR顺序输入0至255的浮点值。softmax第1类作为真人分数。该输入约定来自作者实现，不能与常见的RGB归一化接口混用。

为了保证延迟和精度对照中两类模型的调用条件一致，程序对每个单脸帧都计算活体分数和识别特征。身份显示与注册受活体结果门控：最近5个连续有效结果至少4个通过，并且当前帧也通过。无脸、多脸、结果间隔超过1.5秒或人脸框明显变化时清除历史投票。

## 进程和线程组织

主进程负责摄像头、界面、模板和并发额度。Android根据manifest中的服务进程声明创建独立的`:ai`进程，Messenger通过Binder交换JPEG请求与Bundle结果。单进程配置改用本地执行器，保留相同的三模型接口，便于比较IPC与故障隔离代价。

UI线程处理交互与结果展示；camera-analysis线程读取和转换摄像头帧；ai-local或ai-service线程顺序执行推理。ORT内部每个Session的intra-op线程可选1、2、4，inter-op固定为1。模板文件和日志分别使用独立执行线程。应用的任务队列决定哪些工作等待执行，Linux内核仍负责可运行线程的实际CPU调度。

## 信号量和生产者消费者

摄像头回调是生产者，AI执行器是消费者。主进程用Java Semaphore在转换前申请许可；没有额度时立即关闭该帧。若容量为C、可用许可为A、已申请额度为F，则额度状态满足：

$$
A + F = C
$$

Lease用AtomicBoolean实现幂等归还，防止超时与晚到结果重复释放。服务进程另有最多8项的有界执行队列。普通Java信号量只在线程级别共享，跨进程协调由请求编号、结果、断连及取消协议完成。

## 延迟与I/O事件

程序以elapsedRealtimeNanos记录帧回调、转换、任务投递、服务接收、推理开始结束及UI状态更新。端到端延迟采用应用实际可观测的回调至UI更新区间：

$$
L = t_UI - t_arrival
$$

摄像头硬件时间戳单独保留，在确认具体设备时钟源之前不直接相减。ui_display表示状态已应用到UI，并不保证该时刻像素已经呈现在显示屏。IPC估计为往返时间减去服务驻留时间，包含消息处理与线程唤醒，不能当作纯内核Binder耗时。

# 三、实验设备

| 项目 | 电脑端实际配置 |
|---|---|
| 处理器 | Intel Core i7-14650HX |
| 操作系统 | Windows 11，系统内部版本22631 |
| 编译工具 | Java 17.0.11，Gradle 8.9，Android Gradle Plugin 8.7.3 |
| Android配置 | compileSdk与targetSdk 35，minSdk 26 |
| 摄像头接口 | CameraX 1.4.1，前置摄像头，RGBA_8888，KEEP_ONLY_LATEST |
| 端侧推理 | ONNX Runtime Android 1.22.0，CPU后端 |
| 模型导出检查 | Python 3.9，PyTorch 2.7.1，timm 0.9.16，ONNX opset 17，主机ORT 1.19.2 |
| 实体手机 | 尚未接入，待真机验证 |

电脑端与手机端使用不同平台的运行时。当前模型数值检查及微基准来自Windows CPU，未覆盖CameraX、Android原生算子、Binder编解码和UI绘制时间。

# 四、实验内容

## 工程结构和界面

完整工程由camera、model、ipc、core、storage、telemetry、ui模块组成。识别预览页提供前摄画面、检测框与关键点、身份、活体分数、阶段延迟及注册和删除操作。系统页展示进程连接、PID、线程角色、许可、在途、处理和丢帧计数，并提供可比较的配置和30秒实验记录入口。

![主进程与独立推理进程的数据组织](figures/C01-architecture.png)

图中主进程通过InferenceClient投递工作。独立服务在后台AI线程加载及运行三类ONNX模型，结果返回主进程后归还许可，执行连续活体稳定与本地模板匹配。图为工程结构说明，并非手机运行截图。

## 模型来源和预处理

| 模型 | 输入尺寸 | ONNX体积MiB | 输出 |
|---|---|---|---|
| SCRFD-500M-KPS | 320或640方形 | 2.408 | 框、5点、置信度 |
| EdgeFace-XXS FP32 | 112×112 | 4.868 | 512维特征 |
| EdgeFace-XXS INT8 | 112×112 | 1.815 | 512维特征 |
| MiniFASNetV2 | 80×80 | 1.663 | 3类logits |

SCRFD取自InsightFace官方buffalo_sc模型包，EdgeFace取自作者公开权重，MiniFASNetV2取自Silent-Face-Anti-Spoofing官方仓库。models-manifest.json保存来源URL、原文件与导出文件SHA-256、输入输出形状及转换误差。推理代码、权重的使用条件分别保存在许可说明中，工程用于非商业课程研究。

SCRFD预处理将原图等比例缩放并在右侧或底部补黑，输入为RGB及(pixel−127.5)/128。坐标还原分别使用实际整数缩放后的横纵比例，避免尺寸取整使框和关键点偏移。EdgeFace使用RGB及(pixel−127.5)/127.5。PAD使用原图上下文，不使用识别对齐图，也不除以255。

## 模型转换一致性

prepare_models.py在CPU上载入真实权重，固定随机种子，导出opset 17 ONNX，再用相同输入比较PyTorch和ORT输出。实际检查中，EdgeFace输出形状为1×512，最大绝对误差0.000000954；MiniFASNetV2输出形状为1×3，最大绝对误差0.000000477，均通过预设容差检查。

随后分别加载4个ONNX资产并执行数值输入，检查输出形状和有限性。该检查验证转换和执行接口，不代表人脸识别或活体分类准确率。INT8使用MatMul/Gemm动态量化，保留FP32变体供同条件对照。10组配对数值输入的归一化特征余弦最小值为0.9855，表明量化引入输出差异，后续仍须测量真实人脸的误接受和误拒绝。

## 独立进程及IPC

服务在AndroidManifest.xml中声明为私有且位于独立进程，核心声明为：

```xml
<service android:name=".ipc.InferenceService"
    android:exported="false" android:process=":ai" />
```

客户端使用HELLO与READY建立模型就绪状态，然后发送INFER请求。请求包含编号、单调时钟时间戳、JPEG、配置和实验编号；结果包含人脸数组、活体分数、特征、各阶段耗时及AI进程PID/TID。单帧JPEG上限400 KB，避免Binder事务过大。

调试版提供“模拟AI服务意外终止”按钮，服务只结束自己的进程。客户端在断连时停止提交、结束旧请求、归还许可并按退避间隔重连。5秒推理超时走取消与恢复路径。该实现位置已完成，旧请求提示、新PID及恢复耗时仍须在真机运行后核对。

## 线程和资源释放

每个Session按配置设置ORT线程数。界面切换配置时释放旧后端并重新加载，避免把不同设置混入同一条实验记录。Tensor、Result及Session使用显式关闭，Bitmap在finally中回收。摄像头ImageProxy在所有分支都关闭，防止阻塞后续帧。

```java
options.setIntraOpNumThreads(config.threads);
options.setInterOpNumThreads(1);
options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
```

代码将耗时工作放在AI执行器，ORT再在内部使用指定数量的算子线程。camera-analysis与UI主线程承担各自工作，模板和事件日志也有单独执行通道。单进程与双进程共同使用这套模型接口。

## Semaphore额度控制

AdmissionGate在转换之前尝试获取许可，容量可以选择1、2、8。容量1优先保持实时响应，容量8用于观察较弱限流下的排队代价，仍保留安全上限。

```java
public Lease tryAcquire() {
  if (!permits.tryAcquire()) {
    dropped.incrementAndGet();
    return null;
  }
  accepted.incrementAndGet();
  return new Lease();
}
```

申请成功后返回Lease；成功、异常、超时和会话关闭都会走归还路径。幂等逻辑如下，晚到结果不会增加超过初始容量的许可：

```java
public final class Lease implements AutoCloseable {
  private final AtomicBoolean released = new AtomicBoolean();

  @Override
  public void close() {
    if (released.compareAndSet(false, true)) permits.release();
  }
}
```

服务工作队列也有固定上限。关闭Activity时取消待执行任务、解除服务绑定并结束摄像头分析，下一次进入再建立连接。普通Java Semaphore没有跨进程共享语义，不能把它描述成系统级跨进程信号量。

## 摄像头与I/O事件链

![摄像头事件的系统层次与应用埋点](figures/C02-io-chain.png)

应用能够记录分析回调之后的事件。摄像头硬件及驱动、HAL与系统服务位于应用之外，普通App不编写硬件中断服务程序。设备权限允许时，使用Perfetto补充调度、Binder、CPU频率、界面等系统轨迹。

FrameConverter读取RGBA平面的实际rowStride和pixelStride，按ViewPort裁剪并根据rotationDegrees旋转。前摄预览由CameraX镜像，覆盖层在同一裁剪坐标下翻转横坐标。权限拒绝、没有前摄及绑定异常均显示对应状态。旋转、镜像、切后台和不同手机传感器方向尚待真机验证。

EventLog使用有界异步队列保存JSONL，并记录丢失日志数。应用级UI帧间隔超过32ms会单独标记；它只是卡顿提示，不能代替完整的系统调度分析。collect_device.py可导出事件、设备信息、meminfo、gfxinfo和可选Trace。

## 注册和本地模板

注册入口要求当前单脸且连续活体已通过，并让参与者勾选本人同意。模板支持1至24字的名称，最多30人。同名覆盖需要确认，不同名称但特征相似时拒绝重复注册。删除操作需要再次确认。

模板只保存512维归一化特征，不默认保存原始照片。文件位于应用私有目录，通过Android Keystore提供的AES-GCM密钥加密，并用AtomicFile提交。应用禁用云备份及设备迁移，默认事件不保存姓名或特征向量。模型文件载入失败时不进入可推理状态，也不伪造识别结果。

## 电脑端微基准和模型优化

![真实文件体积与电脑CPU推理预检](figures/C03-host-benchmark.png)

电脑端对5种模型与尺寸组合、线程1/2/4分别执行5次预热，每个配置记录3轮，每轮30次，合计45条分轮汇总及1,350条原始计时。输入是固定数值数组，不是真人测试集。该预检与工程构建处于同一电脑工作环境，后台负载未完全隔离，因此只作为接口和计时工具检查，不作为手机优化效果结论。

EdgeFace文件由5,104,207字节降至1,903,513字节，减少62.7%。线程2的主机预检中，FP32约2.99ms，INT8约3.33ms，体积缩小未在该配置下缩短耗时。

| 模型和输入 | 线程1均值ms | 线程2均值ms | 线程4均值ms |
|---|---|---|---|
| SCRFD 320 | 9.62 | 8.10 | 6.29 |
| SCRFD 640 | 25.18 | 15.15 | 11.03 |
| EdgeFace FP32 | 4.18 | 2.99 | 2.44 |
| EdgeFace INT8 | 3.90 | 3.33 | 2.80 |
| MiniFASNetV2 | 3.63 | 3.13 | 3.00 |

这组数据同时说明，应分别看模型文件大小、数值变化和执行时间。检测320与640的精度代价、INT8的身份阈值影响、手机线程数的最佳取值都需要在同一真机和同一测试集重新比较。

## 构建和逻辑验证

工程在Java 17与Gradle 8.9下完成assembleDebug、testDebugUnitTest、lintDebug及assembleDebugAndroidTest。14项Java测试全部通过，覆盖许可守恒、并发异常与重复归还、NMS、相似变换、归一化、softmax、连续活体判定及非法配置。日志统计工具的2项独立测试通过。

Android Lint最终报告No issues found。调试APK通过签名检查和16 KB压缩包对齐检查，64位原生库的ELF加载段对齐也已核对。APK中的4个ONNX资产与模型清单逐个哈希一致，包含3类真实模型和1个识别量化变体。manifest未申请INTERNET权限。以上检查验证文件与工程，不等于已在手机成功安装。

Windows中文工程路径曾引起测试工作进程无法加载测试类。将完全相同的源文件与模型资产暂存到英文构建目录后解决；暂存清单记录逐文件哈希。另一个实际修正是补充前摄场景下的硬件特性声明，使摄像头权限不会被错误解释成必须具备后置摄像头。

## 真机对照的执行方式

已准备完整记录协议。连接设备后固定型号、系统版本、运行时、模型哈希、输入尺寸、距离、光照与温度条件，每个主要配置预热后记录30秒，至少重复3次，并交替测试配置顺序。主要对照包括单/双进程、线程数、在途1/8、FP32/INT8及检测320/640。

统计脚本输出每轮样本数、均值、P50/P95、有效FPS、应用丢帧比例、采样PSS与CPU时间，并另汇总重复运行的均值与标准差。CameraX内部覆盖且没有进入回调的帧不能计入应用丢弃数。未完成的记录不会并入完整实验。

精度教学协议只使用同意参加的参与者，将已知、未知、打印照片、屏幕照片及屏幕视频分别标注。检测覆盖率、身份误接受/误拒绝、真人误拒绝及攻击误接受分别给出分母。视频相邻帧存在相关性，需补充独立片段和参与者层面的样本数，不能外推为部署级性能。

| 当前验收项 | 状态 |
|---|---|
| 完整源工程与真实模型资产 | 已完成电脑端制作 |
| 可安装格式调试APK与签名检查 | 已完成电脑端构建 |
| 模型转换、14项Java及2项统计测试 | 已通过电脑端检查 |
| 真实前摄、旋转、镜像及生命周期 | 待真机验证 |
| 真人、打印及屏幕攻击与误判样例 | 待真机验证 |
| 手机单/双进程、线程及背压对照 | 待真机验证 |
| 服务断连恢复、Perfetto及手机资源 | 待真机验证 |

# 五、实验总结

本次完成FaceLab的电脑端工程、三模型部署接口、双进程通信、线程与Semaphore控制、模板管理、事件记录、构建和预检工具。关键逻辑测试与模型数值检查均有实际结果，所有模型文件和安装包也有可核对的清单。

主机预检观察到识别量化文件缩小62.7%，但线程2配置的INT8推理没有快于FP32。该结果支持在真实设备上分别比较体积、延迟及精度代价，而不能直接把量化当成必然加速。已有测试未覆盖手机摄像头、原生运行时适配和真实PAD场景，报告保留待验证状态。

当前工程由骆思奇确定课程目标并在辅助开发下完成实现与材料整理，Git保留实际实现阶段记录。后续本人学习应结合源码入口理解进程创建、Binder消息、许可获取和释放，再连接手机执行已有协议，补充真实画面、Trace、误判和对照结果后用于最终答辩。

## 参考资料

[1] 《操作系统》综合实验要求，2026年秋季学期，第1至6页。

[2] Android Developers. CameraX Image Analysis及进程线程文档。https://developer.android.com/media/camera/camerax/analyze

[3] InsightFace. SCRFD与官方模型包。https://github.com/deepinsight/insightface

[4] George等. EdgeFace官方推理工程与XXS权重说明。https://github.com/otroshi/edgeface  https://huggingface.co/Idiap/EdgeFace-XXS

[5] Minivision. Silent-Face-Anti-Spoofing官方工程、模型与输入变换。https://github.com/minivision-ai/Silent-Face-Anti-Spoofing

[6] ONNX Runtime. Java API及Android运行说明。https://onnxruntime.ai/docs/get-started/with-java.html
