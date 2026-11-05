本实验围绕 Android 端侧人脸分析应用，将进程管理、线程调度、同步互斥和设备 I/O 等操作系统知识落实为可运行、可观测的工程。系统采用 CameraX 获取前置摄像头图像，以 SCRFD 完成人脸框与五点定位，以 EdgeFace-XXS 生成身份特征，以 MiniFASNetV2 输出活体分类分数。主进程负责交互、采集和本地模板管理，独立 AI 服务通过 Messenger/Binder 接收请求并返回结果；信号量约束在途任务数量，避免实时视频持续积压。

工程在 Android 15 x86_64 模拟器中完成原生模型执行、跨进程通信、身份模板操作、页面切换、横竖屏、前后台切换和服务故障恢复测试。性能实验固定摄像头回放输入，对七种配置分别进行三轮 30 秒记录，并保留逐帧事件、进程资源数据和系统跟踪。图像转换优化将 640×480 RGBA 解码阶段的平均耗时由 11.56 ms 降至 0.27 ms，验证了模型之外的数据准备开销对端到端性能的影响。

本文说明需求分解、模型预处理、进程通信协议、线程与信号量设计、I/O 时序、测试方法和测量结果，并给出完整工程的构建与复现入口。模拟器使用公开样例回放，实验结论对应软件功能与该虚拟环境下的性能；课程规定的实体手机现场验收及真人、打印和屏幕攻击测试留待接入手机后完成。

关键词：Android；进程通信；线程调度；信号量；CameraX；端侧推理


# 1 实验目标与运行环境

## 1.1 任务与实现范围

本实验实现 FaceLab 端侧人脸分析系统，将连续图像输入与操作系统机制联系起来。对于每帧图像，系统需要完成采集、格式转换、推理、身份匹配和界面更新；对于整个应用，还需要处理用户权限、进程断开、线程协作、任务超时以及页面生命周期。实验重点因此既包括模型输出是否符合接口，也包括数据由哪个进程、哪个线程处理，以及资源何时归还。

课程综合实验要求使用真实的人脸检测、识别和活体模型，提供单进程与双进程对照，展示线程、IPC、同步和 I/O 证据，并对优化方案进行重复测量[1]。本项目采用原生 Java Android 工程，模型通过 ONNX Runtime 在本机 CPU 执行。识别模板保存在应用私有目录，应用清单不申请网络权限，安装后无需联网推理。

| 课程主题 | 工程实现 | 观测依据 |
|---|---|---|
| 人脸分析 | SCRFD、EdgeFace-XXS、MiniFASNetV2 | 框点、特征、分数及阶段时延 |
| 进程与 IPC | 主进程及独立 :ai 服务，Messenger/Binder | 不同 PID、请求编号与收发事件 |
| 线程调度 | UI、图像分析、AI、存储、日志分别执行 | TID、线程名、ORT 线程配置 |
| 同步与背压 | Semaphore、幂等 Lease、有界执行队列 | 许可、在途、处理、丢弃和错误计数 |
| 设备 I/O | CameraX 回调、图像转换、推理和 UI 更新 | 单调时间戳、Trace 与系统跟踪 |
| 实验对照 | 进程、线程、队列、输入尺寸及量化变体 | 三轮原始日志和均值、P50、P95 |

## 1.2 开发与构建环境

应用使用 Java 17、Android Gradle Plugin 8.7.3 和 Gradle 8.9。最低支持 Android 8.0，即 API 26，编译及目标 API 为 35。CameraX 版本为 1.4.1，Android 端 ONNX Runtime 为 1.22.0。构建使用固定版本依赖和 Gradle 分发包校验值，模型资产也以 SHA-256 记录。这样可以把源码变化、模型变化与运行环境变化分别追踪。

Windows 主机使用 Intel Core i7-14650HX。模型导出环境使用 PyTorch 2.7.1、torchvision 0.22.1 和 ONNX Runtime 1.19.2。模型导出与 Android 实际执行使用不同运行时版本，因此除电脑上的数值对照，还在 Android 进程内执行四个模型资产，检查输出形状及数值有限性。

工程目录包含中文时，Windows/JDK 的 Gradle 测试子进程曾出现类加载问题。构建脚本将参与构建的源码和资产复制至英文路径，再逐文件核对哈希。交付的中文目录是完整源工程，英文工作目录承担构建，二者不依赖软链接传递业务文件。

## 1.3 Android 模拟环境

手机端测试使用官方 Android Emulator 37.2.13，系统镜像为 AOSP Android 15 API 35 x86_64。虚拟设备采用 Pixel 6 配置、4 个虚拟 CPU 核心、4096 MB 内存和 1080×2400 屏幕；Windows Hypervisor Platform 提供虚拟化加速，SwiftShader 提供图形渲染。ADB 序列号为 emulator-5554。

HBuilderX 5.15 已安装在电脑上。HBuilderX 的 App 运行功能通过 ADB 连接 Android 设备或模拟器，模拟器运行环境需要另外配置[2]。本工程属于原生 Gradle Android 项目，APK 由 Gradle 构建，安装、日志采集和模拟器测试使用 Android SDK 工具完成。这个分工保留了课程要求中的原生进程、线程和 Binder 行为。

前置虚拟摄像头使用官方模拟器支持的 imagefile 输入[3]，固定回放 MiniFASNet 公开仓库中的 image_T1.jpg。其原图为 480×640 像素，文件哈希与来源写入测试清单。回放数据经过实际 CameraX、RGBA 转换、JPEG、Binder 和 Android 原生推理链路；应用没有为模拟器替换成预设人脸框、固定特征或固定分数。

## 1.4 证据组织与测量边界

工程把电脑模型预检、Android 自动化测试、摄像头运行日志和界面截图分别保存。截图证明操作当时的页面状态，JSONL 事件用于重建请求时序，测试日志用于确认断言，系统跟踪用于观察调度及应用 Trace。不同证据相互补充，避免仅凭一张界面图推断整条链路正确。

公开静态图像用于可重复的软件测试，Fixture_A 仅是测试标签。活体模型对回放图像给出的高分属于模型输出，不代表模拟器中出现了真人，也不能换算为真人和攻击样本的识别准确率。本文性能数字明确区分 Windows 数值输入微基准与 Android 模拟器整条流水线；实体手机的温控、功耗、摄像头成像和 PAD 场景另按课程要求验收。

# 2 系统总体设计

## 2.1 分层结构

FaceLab 分为交互与采集、任务调度、模型推理、模板存储和事件记录五部分。MainActivity 连接用户操作与 CameraX 生命周期，InferenceClient 将本地和远程推理统一为相同的请求接口，FaceEngine 实现模型流水线。TemplateStore 仅处理身份模板，EventLog 负责结构化事件，二者都不阻塞 UI 线程。

![图2-1 FaceLab 模块与数据流](figures/architecture.png){width=14.8cm}

| 模块 | 主要文件 | 责任 |
|---|---|---|
| 界面与采集 | MainActivity、FaceOverlay | 权限、前摄、框点、参数与交互 |
| 输入转换 | FrameConverter | 行跨度、裁剪、旋转、缩放和 JPEG |
| 推理调度 | InferenceClient、InferenceService | 后端选择、请求寿命、超时和恢复 |
| 模型算法 | FaceEngine、Geometry、LiveWindow | 检测解码、对齐、特征和连续帧判定 |
| 同步 | AdmissionGate | 在途许可申请与一次性归还 |
| 持久化 | TemplateStore、EventLog | 加密模板和异步实验事件 |

## 2.2 一帧数据的处理过程

CameraX 把图像交给 camera-analysis 执行器。应用首先申请任务许可，未取得许可时立即关闭 ImageProxy，并增加应用层丢帧计数。取得许可后才进行格式转换，从而避免为最终会被丢弃的帧支付 JPEG 编码和复制成本。

转换后的 JPEG 不超过 400 KB。在双进程模式下，请求通过 Messenger 发往 :ai 服务；在单进程模式下，请求进入本地 AI 执行器。两种模式采用同样的 JPEG 编解码路径和同样的 FaceEngine，尽量减少进程对照中输入处理不一致的影响。

FaceEngine 先检测所有人脸并做 NMS。仅有一张人脸时，系统计算活体分数和身份特征。输出包含图像尺寸、人脸框、五点坐标、特征、模型阶段时间和执行进程信息。UI 主线程接收结果，更新连续帧活体判定、模板匹配和显示，然后结束该请求的寿命。

## 2.3 状态与故障处理

模型初始化与摄像头初始化是两个独立过程。界面可以先显示模型连接状态，也可以等待摄像头权限。只有推理后端就绪且信号量允许时，采集线程才投递任务。模型初始化失败、输入错误、服务断开和请求超时都通过显式状态和错误事件反馈，不以保留上一帧身份代替当前结果。

后台切换时解除 CameraX 绑定，停止分析回调并关闭后端。再次进入前台时重建连接和摄像头绑定。Activity 重建后重新加载加密模板，但不保存上一帧活体确认状态，因为旧画面无法证明当前摄像头前仍是同一对象。

## 2.4 界面与实验操作

识别预览页显示前摄画面、人脸框和关键点、身份状态、活体分数、相似度、阶段时间和有效 FPS。注册和删除入口位于结果下方。系统页显示两个 PID、线程角色、信号量许可、在途任务、处理与丢弃计数、IPC 指标和最近 60 帧时延。

系统页同时提供进程、线程、队列、检测尺寸、量化和阈值配置。应用配置后关闭旧后端并加载新后端，实验记录以配置标签关联。每次记录持续 30 秒，结束后保留 run_start 与 run_end，统计器只纳入完整运行。

![图2-2 模拟器中的识别预览与系统状态](figures/ui-overview.png){width=14.8cm}

# 3 人脸分析模型与算法

## 3.1 模型选择和转换

检测采用 SCRFD-500M-KPS，识别采用 EdgeFace-XXS，活体分类采用 MiniFASNetV2。三者承担不同任务：检测给出位置，识别生成可比较的特征，PAD 判断图像是否符合真人成像特征。检测到人脸并不等价于确认身份，身份相似度高也不等价于活体通过。

模型脚本从记录来源下载权重，导出固定 opset 17 的 ONNX，并保存输入输出契约。EdgeFace 与 MiniFASNet 分别使用同一输入对照 PyTorch 和 ONNX Runtime。最大绝对误差分别为 9.54×10⁻⁷ 和 4.77×10⁻⁷，说明导出接口在该数值检查下保持一致。Android 自动化测试进一步验证资产可被端侧运行时实际加载和执行。

| 模型资产 | 输入 | 输出及用途 | 文件大小 |
|---|---|---|---|
| SCRFD-500M-KPS | 1×3×320×320 或 640×640 | 三尺度分数、框和五点，共9个输出 | 2,524,817 B |
| EdgeFace-XXS FP32 | 1×3×112×112 | 512维身份特征 | 5,104,207 B |
| EdgeFace-XXS INT8 | 1×3×112×112 | 512维身份特征 | 1,903,513 B |
| MiniFASNetV2 | 1×3×80×80 | 3类 logits | 1,743,534 B |

INT8 变体对 MatMul/Gemm 使用动态量化，文件大小减少 62.7%。量化是否更快取决于算子实现、输入规模、线程数和目标 CPU，不能仅由文件体积推断。实验保留 FP32 默认配置，并对 INT8 单独测量。

## 3.2 SCRFD 输入和输出解码

检测输入采用 RGB 通道，像素按 (pixel−127.5)/128 归一化。图像等比例缩放到输入方形范围，并在右侧及底部补黑。模型在 stride 为 8、16、32 的三个尺度上输出候选，每个位置有两个锚点。模型输出到原图坐标的恢复需要使用实际缩放后的宽高比例，以避免整数尺寸取整带来的偏差。

设锚点中心为 $(c_x,c_y)$，模型输出到边界的距离为 $(l,t,r,b)$，尺度步长为 $s$，则输入图上的预测框为：

$$B=(c_x-sl,\ c_y-st,\ c_x+sr,\ c_y+sb).$$

候选首先经过 0.5 的置信度阈值，再按分数降序进行非极大值抑制。两个框的交并比定义为：

$$\operatorname{IoU}(A,B)=\frac{|A\cap B|}{|A\cup B|}.$$

与已保留框 IoU 大于 0.4 的候选被抑制，最多保留 10 张人脸。五点坐标与框使用相同尺度恢复。人脸框和关键点保留在未镜像的分析图坐标系，绘制时按前置预览的镜像关系变换，避免同时镜像输入和覆盖层造成二次翻转。

FaceEngine.detect 的框点解码核心摘录：

```java
for (int index = 0; index < count; index++) {
  float confidence = scores.get(index);
  if (confidence < .5f) continue;
  float x = (index / 2 % grid) * stride, y = (index / 2 / grid) * stride;
  if (x >= width || y >= height) continue;
  float[] row = new float[15];
  row[0] = clamp((x - boxes.get(index * 4) * stride) / sx, 0, image.getWidth());
  row[1] = clamp((y - boxes.get(index * 4 + 1) * stride) / sy, 0, image.getHeight());
  row[2] = clamp((x + boxes.get(index * 4 + 2) * stride) / sx, 0, image.getWidth());
  row[3] = clamp((y + boxes.get(index * 4 + 3) * stride) / sy, 0, image.getHeight());
  row[4] = confidence;
  for (int k = 0; k < 5; k++) {
    row[5 + 2 * k] = (x + points.get(index * 10 + 2 * k) * stride) / sx;
    row[6 + 2 * k] = (y + points.get(index * 10 + 2 * k + 1) * stride) / sy;
  }
  if (row[2] > row[0] && row[3] > row[1]) candidates.add(row);
}
```

这段实现同时检查输出数量和张量形状。接口不符时直接产生错误，比把错误形状强行解释为框坐标更容易定位模型版本问题。NMS 和几何变换也有独立的 Java 测试。

## 3.3 五点对齐与身份特征

人脸识别需要把眼睛、鼻尖和嘴角变换到统一位置。系统以五个检测点拟合到 ArcFace 的 112×112 模板，求解具有旋转、统一缩放和平移的相似变换。其形式为：

$$\begin{bmatrix}u\\v\end{bmatrix}=\begin{bmatrix}a&-b\\b&a\end{bmatrix}\begin{bmatrix}x\\y\end{bmatrix}+\begin{bmatrix}t_x\\t_y\end{bmatrix}.$$

通过最小二乘同时利用五组点，得到参数后对原图采样，形成 112×112 RGB 输入。EdgeFace 的像素归一化为 (pixel−127.5)/127.5。输出 512 维特征先做 L2 归一化，再保存或匹配；零范数、非有限值和维数不符属于无效特征。

对于归一化特征 $x$ 与模板 $y$，余弦相似度可直接写为：

$$s(x,y)=x^T y.$$

应用搜索本地模板中的最高分，达到身份阈值时返回对应标签，否则显示未知身份。默认 0.65 是教学初值。注册时同名模板需要覆盖确认，不同名称但特征过于接近时拒绝重复登记。阈值调整改变误接受与误拒绝之间的取舍，需要在实际参与者数据上校准。

## 3.4 活体预处理与连续帧判定

MiniFASNetV2 使用包含人脸周边上下文的区域。系统在原图上以检测框中心扩展 2.7 倍，在边界范围内调整裁剪，再缩放为 80×80。输入为 BGR、float 0–255，保持作者模型的预处理约定[6]；这里不复用 EdgeFace 的 RGB 归一化。三个 logits 经 softmax 得到概率，其中索引 1 对应真人类别。

单帧分数可能受姿态、模糊和裁剪影响，因此界面采用最近五帧至少四帧通过的规则，而且当前帧也必须通过。无脸、多脸、超过 1.5 秒未得到新结果或框位置变化过大时重置窗口。注册和身份显示均依赖这一稳定判定，避免旧的确认状态延续到新的输入对象。

LiveWindow.update 的连续帧判定：

```java
public boolean update(float[] box, float score, float threshold, long nowMillis) {
  if (previous == null || nowMillis - lastMillis > 1500 || Geometry.iou(previous, box) < .3f)
    votes.clear();
  previous = box.clone();
  lastMillis = nowMillis;
  votes.addLast(score >= threshold);
  if (votes.size() > 5) votes.removeFirst();
  int count = 0;
  for (boolean vote : votes) if (vote) count++;
  // Current PAD result must also pass, so a stale majority cannot admit an attack frame.
  return votes.size() == 5 && count >= 4 && score >= threshold;
}
```

模型连续输出不等于活体系统的安全保证。尤其在静态回放中，分数稳定只说明相同输入得到一致输出。真人、打印照片和屏幕回放的误判率应使用清楚的样本与片段分母测量，不把视频连续帧当作大量独立受试者。

## 3.5 模型结果与系统性能的联系

每个单人脸帧都会执行活体和识别模型，是否显示身份由 UI 判定。这使 FP32/INT8、线程和进程对照中的工作负载保持一致，不会因为某个配置恰好拒绝活体而跳过识别。无脸或多脸时仅执行检测，统计器因此仅对单脸帧计算 PAD 和识别阶段的均值。

模型耗时也不是整帧耗时。采集图像转换、JPEG 编解码、消息投递、队列等待和 UI 调度共同构成端到端时延。后续实验同时保留阶段时间和端到端时间，分析瓶颈位于模型计算还是数据流转。


# 4 进程通信与线程同步

## 4.1 独立 AI 进程

Android 默认把同一应用组件放入同一进程。服务清单中的 android:process=":ai" 将 InferenceService 放入私有命名进程，系统在绑定服务时按需创建该进程[7]。主进程与服务进程拥有不同的虚拟地址空间，因此不能直接共享 Java 对象、线程队列或 Semaphore 实例。

```xml
<service
    android:name=".ipc.InferenceService"
    android:exported="false"
    android:process=":ai" />
```

服务不导出到其他应用。主进程通过 bindService 获取 IBinder，再包装为 Messenger。服务持有自己的模型会话和 AI 执行器，主进程持有 UI、采集、模板以及请求管理状态。Android 自动化测试断言服务回传 PID 与测试所在应用进程 PID 不同，实际系统页同时显示两者。

单进程对照使用 ai-local 执行器，在主进程中创建相同模型。单进程省去远程消息往返和第二个进程的固定内存开销，但原生模型故障与 UI 共享进程寿命。双进程提供故障隔离及独立的资源观测，代价由测量结果确定。

## 4.2 Messenger 协议与请求编号

协议使用 HELLO、READY、INFER、RESULT、ERROR 和取消消息。HELLO 携带运行配置，READY 确认模型加载完成并给出服务 PID；INFER 携带 JPEG、请求编号、采集到达时间、发送时间和记录编号。服务返回模型阶段时间、框点、特征及执行线程信息。

| 消息 | 发送方向 | 关键内容 |
|---|---|---|
| HELLO | 主进程至服务 | 线程、输入尺寸、量化配置 |
| READY | 服务至主进程 | 模型就绪、AI PID |
| INFER | 主进程至服务 | request_id、JPEG、arrival_ns、send_ns |
| RESULT | 服务至主进程 | 框点、分数、特征、阶段时间、PID/TID |
| ERROR | 服务至主进程 | 原请求编号与错误原因 |
| CANCEL_ALL | 主进程至服务 | 结束失效服务会话和在途工作 |

请求编号用于把两进程中的事件配对。客户端在投递时捕获本次 run_id，而不是在结果回来时读取当前界面的记录编号；否则，用户在推理过程中结束或切换记录，会把旧请求错误归到新实验。UI 同时忽略早于最近展示编号的结果，避免晚到数据覆盖新状态。

InferenceService 中 INFER 消息的工作线程处理摘录：

```java
worker.execute(
    () -> {
      try {
        byte[] jpeg = data.getByteArray("jpeg");
        if (engine == null || jpeg == null || jpeg.length > 400_000)
          throw new IllegalStateException("Invalid frame or models not ready");
        Bundle result = engine.infer(jpeg, id, data.getLong("arrival_ns"));
        result.putLong("service_receive_ns", received);
        result.putLong("send_ns", data.getLong("send_ns"));
        send(reply, Protocol.RESULT, result);
        if (SystemClock.elapsedRealtime() - lastResource > 1000) {
          lastResource = SystemClock.elapsedRealtime();
          log.resource(data.getString("config", "unknown"), data.getString("run_id", ""));
        }
      } catch (Exception e) {
        failure(reply, id, "推理失败: " + e.getMessage());
      }
    });
```

服务的 Messenger 回调在其主线程接收消息，实际推理转交给专用执行器。这样 Binder 消息处理不会被一次模型调用长时间阻塞，取消、错误和状态处理仍有执行机会。JPEG 长度在调用前检查，超过 400 KB 时拒绝投递，以控制 Binder 数据负担。

## 4.3 线程职责与调度对照

UI 主线程负责控件、权限结果、绘制状态和生命周期，不直接执行 ONNX 推理。camera-analysis 线程负责图像转换和提交；ai-service 或 ai-local 线程串行执行一帧的模型流水线；template-storage 负责加密模板读写；evidence-writer 负责 JSONL 文件写入。分工减少了较慢 I/O 或计算占用 UI 事件循环的机会。

ORT 的 intra-op 线程数与应用执行器数量不同。应用层始终只有一个 AI 消费者，ORT 在单个模型内部使用 1、2 或 4 个线程并行执行算子，inter-op 固定为 1。线程越多不一定越快，小模型可能受到同步、缓存和调度开销限制。状态页列出配置，事件记录实际执行 TID，实验分别比较三种 intra-op 设置。

| 执行上下文 | 主要工作 | 约束 |
|---|---|---|
| UI main | 用户交互、匹配展示、状态采样 | 避免阻塞等待模型 |
| camera-analysis | ImageProxy 转换与任务投递 | 每次回调最终关闭图像 |
| ai-service / ai-local | 检测、活体、特征提取 | 单个应用层消费者 |
| ORT 工作线程 | 单模型算子内部并行 | intra-op 为1/2/4，inter-op为1 |
| template-storage | Android Keystore 与文件提交 | 与 UI 分离 |
| evidence-writer | 有界日志队列写盘 | 队列满时计数，不阻塞推理 |

## 4.4 信号量与生产消费

摄像头持续产生帧，AI 消费速度随输入与调度变化。若不约束积压，系统可能在持续展示过时画面的同时消耗越来越多内存。AdmissionGate 使用公平 Semaphore 表示允许在途的任务额度，生产者通过 tryAcquire 非阻塞申请。没有额度时丢弃当前应用回调中的帧，而不是让采集线程等待消费者。

设可用许可为 $A$，在途任务为 $F$，容量为 $C$，同一时刻满足：

$$A+F=C,\qquad 0\leq F\leq C.$$

许可被封装到 Lease，再由 Ticket 关联请求编号。Lease 使用 AtomicBoolean 实现幂等 close，同一请求即使同时经过超时、断连或晚到结果分支，也只归还一次许可。仅在主进程中操作这一信号量；跨进程的工作通过请求协议关联，不能把它描述成两个进程直接共享的内核信号量。

AdmissionGate.Lease 的一次性归还：

```java
public final class Lease implements AutoCloseable {
  private final AtomicBoolean released = new AtomicBoolean();

  @Override
  public void close() {
    if (released.compareAndSet(false, true)) permits.release();
  }
}
```

容量 1 表示尽量保持数据新鲜，容量 8 表示允许较深的应用排队对照。AI 执行器自身也使用有界队列；队列拒绝、输入异常和连接失败均进入请求收尾。统计同时记录丢帧比例和有效 FPS，因为丢弃更多旧帧并不必然是缺陷，可能换取更短的等待时间。

## 4.5 超时 断连与资源归还

单个请求的默认超时为 5 秒。客户端从 pending 表移除失效请求，取消计时器并归还其 Ticket。远程模式发送取消消息并使服务会话结束，后续建立新连接；本地模式对当前 ORT RunOptions 请求终止，并用活动请求编号避免误取消较新的任务。

服务意外退出后，ServiceConnection 通知客户端。客户端停止旧后端提交，对旧请求统一收尾，退避后重新绑定。界面保留在主进程内，重新就绪时显示新的 AI PID。模拟器的故障按钮仅终止本应用的 :ai 服务，实际验证了主界面继续可用、服务 PID 更新并恢复人脸结果。

| 观测 | 实际记录 |
| --- | --- |
| 主进程PID | 2481 |
| 故障前AI PID | 2505 |
| 恢复后AI PID | 3507 |
| 自动操作观测间隔 | 6.08 s，包含轮询及界面操作 |

异常输入还通过 Android 测试直接送入真实服务。测试先提交无效 JPEG，等待 ERROR，再检查许可恢复到 1、在途为 0，随后提交有效黑帧并确认正常返回。它覆盖了“报错之后还可以继续处理”的行为，单纯检查错误消息不足以证明资源没有泄漏。

# 5 摄像头 I/O 与本地数据

## 5.1 从设备输入到界面更新

摄像头输入由硬件、驱动、HAL、系统相机服务和 CameraX 共同完成。普通应用接收的是框架提供的图像回调，不直接编写摄像头硬件中断服务程序。系统层完成缓冲区流转后，分析执行器读取 ImageProxy，应用再进行转换、推理和界面状态更新[8]。

![图5-1 摄像头 I/O 分层与可观测时间点](figures/io-chain.png){width=14.8cm}

应用使用 elapsedRealtimeNanos 记录跨进程一致的开机单调时间，保存 frame_callback、frame_converted、task_submit、ipc_receive、infer_start、infer_end、result_receive 和 ui_display。传感器时间戳也原样保留，但在确认时间源之前不与应用时钟直接相减。端到端时延定义为：

$$L=t_{\mathrm{ui}}-t_{\mathrm{callback}}.$$

ui_display 表示 UI 状态已经应用，不等于像素已经完成屏幕扫描输出。IPC 传输估计用往返时间扣除服务停留时间，其中仍含调用方与接收方调度，不能当作纯 Binder 内核耗时。给指标保留清楚的定义，才能解释不同配置之间的变化。

## 5.2 图像格式 旋转与镜像

CameraX 使用 RGBA_8888 分析输出，并设置 KEEP_ONLY_LATEST。FrameConverter 按 plane 的 pixelStride、rowStride 和 ByteBuffer 当前 position 读取，不能假设每行紧密排列。完成 ViewPort 裁剪和旋转后，将最长边限制为 640，再使用 JPEG 质量 90 编码。

Preview 与 ImageAnalysis 加入同一个 UseCaseGroup，使用预览 ViewPort，使框点与可见画面对应。前置预览的镜像只在覆盖层绘制时处理。横屏时界面把摄像头和结果改为左右布局，避免结果文字与按钮占满高度后把预览挤成细条；结果区域可以滚动以适应较小窗口。

FrameConverter.rgbaBitmap 的紧密布局快速分支摘录：

```java
if (pixelStride == 4) {
  Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
  bitmap.setHasAlpha(false);
  if (rowStride == width * 4) {
    bytes.limit(base + Math.multiplyExact(Math.multiplyExact(width, height), 4));
    bitmap.copyPixelsFromBuffer(bytes);
  } else {
    byte[] packed = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
    for (int y = 0; y < height; y++) {
      bytes.position(base + y * rowStride);
      bytes.get(packed, y * width * 4, width * 4);
    }
    bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(packed));
  }
  return bitmap;
}
```

测试覆盖紧密 RGBA、带行填充、非零 position、不同 pixelStride 以及红绿蓝通道顺序。正常 4 字节像素使用批量复制；有行填充时逐行去除 padding；非常规布局保留逐像素分支。ByteBuffer 使用 duplicate，避免改变 CameraX 所持有缓冲区的状态。

## 5.3 图像转换优化

最初实现对每个像素分别执行 ByteBuffer.get，再写入 int 数组。实际模拟器流水线中，frame_callback 到 frame_converted 经常占用比三模型合计更长的时间。因此单独构建 Android 分阶段计时，将 RGBA 解码、90 度旋转和 JPEG 编码分开测量，使用同一 640×480 确定性图案输入。

每个版本执行三轮，每轮预热 5 次、记录 30 次。基线 RGBA 解码平均为 11.56 ms，批量复制后为 0.27 ms，下降约 97.6%。阶段中位数分别为 10.35 ms 和 0.26 ms。该微基准隔离了像素读取路径；完整流水线另以摄像头回放对照衡量，不能把阶段倍数直接当作整机 FPS 倍数。

![图5-2 Android 图像转换分阶段对照](figures/conversion.png){width=14.8cm}

| 阶段 | 基线均值 ms | 优化后均值 ms | 每版本记录数 |
| --- | --- | --- | --- |
| RGBA解码 | 11.565 | 0.275 | 90 |
| 旋转 | 2.886 | 1.692 | 90 |
| JPEG编码 | 1.568 | 0.991 | 90 |

旋转和 JPEG 阶段也随运行状态有所变化，不能把所有差异都归因于一处代码。此次修改的直接对象是 RGBA 拷贝，颜色与布局回归测试约束了输出语义。完整记录保留所有逐次计时，方便检查均值是否受少数峰值影响。

## 5.4 相机生命周期问题与修复

实际自动化操作暴露出一个启动竞态：模型和摄像头刚启动时切换到系统页，原实现把包含 PreviewView 的页面设置为 GONE。预览表面尚未创建便失去布局，CameraX 等待 SurfaceRequest 超过 5 秒后报配置超时，系统页一直显示零处理帧。

修复后，识别预览保持布局，系统页以不透明背景覆盖它，同时关闭背后页面的无障碍焦点。这样切页不会销毁采集所需表面，系统页的配置与记录仍使用同一摄像头流水线。回归脚本在启动后立即切换系统页，等待“已处理”计数增加，证明问题对应的触发路径已经恢复。

前后台切换采用不同策略：进入后台时确实解绑摄像头并关闭推理客户端，避免应用不可见时继续采集。返回前台重新绑定，清空旧活体窗口和 FPS 计数。Android 15 的状态区域与应用统一为深色背景，主要文字和操作使用高对比配色。手机界面沿用深色青绿视觉风格，摄像头区域、结果与按钮保持一致的间距和层级。

## 5.5 加密模板与删除语义

模板只保存名称和归一化 512 维特征，不保存注册照片。TemplateStore 使用 Android Keystore 生成 AES 密钥，以 GCM 模式加密 JSON；文件前部保存随机 IV，随后保存密文和认证标签。AtomicFile 负责原子提交，只有文件保存成功才更新内存中的模板列表。

注册要求勾选同意，并限制名称为 1 至 24 个字符、模板最多 30 个。同名覆盖使用确认对话框，近似人脸的异名登记被拒绝。删除后将剩余模板重新加密保存，清空当前识别状态。测试既检查删除后页面回到未知身份，也重新启动进程验证删除结果持久化。

Android 自动化测试使用隔离目录检查加密往返、重复拒绝、覆盖、删除及篡改拒绝。容量测试以30条稠密合成特征验证持久化，文件大小为322,182 B；读取上限调整为512 KiB后，重载完整保留30条记录。应用禁用备份，性能日志不写入姓名、照片或特征向量。

# 6 实验设计与结果分析

## 6.1 验证层次

验证按算法逻辑、Android 原生执行和完整 UI 流程分层进行。纯 Java 测试覆盖几何、NMS、特征归一化、连续帧判定和许可归还；Android 测试调用真实 ORT、Binder 与 Keystore；外部 UI 驱动操作正在运行的 FaceLab，避免把目标应用重新启动误当作正常的状态恢复。

| 验证层次 | 数量 | 结果与内容 |
| --- | --- | --- |
| Java逻辑测试 | 14 | 全部通过：几何、NMS、活体窗口、许可守恒 |
| Android原生测试 | 8 | 全部通过：模型、Binder、异常恢复、模板容量与加密、转换 |
| 外部UI流程 | 7 | 全部通过：注册、删除、切页、横屏与恢复 |
| Python统计测试 | 2 | 全部通过：完整运行筛选及统计口径 |
| 构建与Lint | 最终APK | 构建成功，Lint无错误和警告 |

外部驱动作为单独 APK 使用框架 UiAutomation，读取实际无障碍节点并执行点击、填写和滚动。每一步以可见状态或进程信息作断言，保存截图和结果记录。它不内嵌在交付应用的业务路径中，普通使用不需要安装该工具。

## 6.2 手机端交互实验

模拟器预览中可见真实模型计算出的框、五点、活体分数和阶段时间。固定样例最初没有模板，显示未知身份；注册 Fixture_A 后出现标签及接近 1 的相似度；删除并重启后回到未知身份。这里验证的是同一回放样例的模板流转，身份标签不对应真实用户登记。

![图6-1 样例注册确认及注册后的匹配结果](figures/ui-enrollment.png){width=14.8cm}

未经勾选直接点击注册时，对话框保持打开，模板没有提交。后台恢复时摄像头重新产生结果。服务故障注入后 AI PID 变化，主进程仍存在，模型重新就绪后继续显示结果。横屏截图显示相机与结果区域并排，预览不再被挤压到顶部。

![图6-2 横屏布局与侧向回放输入](../evidence/emulator/screenshots/preview-landscape.png){width=14.8cm}

| 实际操作 | 结果 |
| --- | --- |
| 启动后立即切系统页 | 通过 |
| 注册同意检查 | 通过 |
| 注册与匹配回放样例 | 通过 |
| 后台返回 | 通过 |
| 横屏布局与持续输入 | 通过 |
| AI服务终止与重连 | 通过 |
| 删除后重启 | 通过 |

## 6.3 配置对照方法

完整性能实验固定 v1.2.0 APK、同一 AVD、前摄样例和阈值，模板库为空。每个配置重启并预热10秒，再记录30秒；七配置各三轮，后两轮轮换顺序。v1.2.1 仅修复模板读取容量，采集、推理和调度代码一致；性能版本APK随包保留，其哈希见运行清单。采集阶段不进行PPT渲染或模型导出，主机后台负载未完全隔离。

基准配置为双进程、ORT 线程 2、在途 1、检测尺寸 320 和 EdgeFace FP32。其余配置每次改变一个因素，分别为单进程、ORT 线程 1、线程 4、在途 8、检测尺寸 640 和 EdgeFace INT8。完整实验共 21 次，每次结果由实际 run_start 与 run_end 确认，原始日志中的场景标签为 emulator_replay。

| 变量 | 基准 | 对照 | 保持不变的条件 |
|---|---|---|---|
| 进程 | dual | single | JPEG输入、三模型、线程2 |
| ORT内部线程 | 2 | 1、4 | 双进程、在途1、320、FP32 |
| 在途上限 | 1 | 8 | 双进程、线程2、320、FP32 |
| 检测尺寸 | 320 | 640 | 双进程、线程2、在途1 |
| 特征模型 | FP32 | 动态INT8 | 其余流水线相同 |

## 6.4 时延与吞吐量

| 配置 | 展示帧数 | 均值±SD ms | P50 ms | P95 ms | 有效FPS |
| --- | --- | --- | --- | --- | --- |
| 双进程2线程 基准 | 1259 | 56.63±2.29 | 53.76 | 78.35 | 13.79 |
| 单进程2线程 | 1324 | 50.54±0.64 | 48.45 | 67.76 | 14.57 |
| 双进程1线程 | 1215 | 55.41±20.25 | 50.11 | 80.66 | 13.36 |
| 双进程4线程 | 928 | 80.68±3.18 | 77.34 | 125.99 | 10.19 |
| 在途上限8 | 1825 | 368.86±15.45 | 374.00 | 487.20 | 20.08 |
| 检测输入640 | 993 | 76.12±6.40 | 73.32 | 107.74 | 10.99 |
| 特征模型INT8 | 1100 | 68.27±14.12 | 59.18 | 129.74 | 12.15 |

表中 P50 和 P95 先在每次 30 秒运行内计算，再对三次运行汇总。有效 FPS 使用完整窗口内展示结果数除以持续时间。单帧记录相互相关，因此这些重复用于描述该场景下的运行波动，不作为跨用户识别精度的独立样本。

![图6-3 七种配置的端到端时延与有效 FPS](figures/matrix.png){width=14.8cm}

基准配置三轮的平均端到端时延为 56.63 ms，有效吞吐量为 13.79 FPS。单进程2线程的对应时延为 50.54 ms。二者差异包含远程通信及进程调度，也受到同一主机运行波动影响。ORT 1、2、4线程的均值分别为 55.41、56.63 和 80.68 ms，说明应按实际流水线选择线程数。

在途上限8的 P95 为 487.20 ms，基准为 78.35 ms。检测输入提高到640后，平均时延为 76.12 ms；INT8 特征模型的平均时延为 68.27 ms。这些数字直接对应本次固定回放条件，不预设某个优化选项一定更快。

在途上限影响队列等待和帧的新鲜程度。应用层丢帧率仅统计进入分析回调后因额度不足而丢弃的帧，不包含 CameraX 在 KEEP_ONLY_LATEST 内部覆盖、从未交付给应用的帧。比较排队方案时，不能只看处理帧数，还要同时观察 P95 时延和错误计数。

## 6.5 CPU 内存与模型优化

| 配置 | CPU 单核% | 采样PSS MiB | 应用丢帧% | 请求错误 |
| --- | --- | --- | --- | --- |
| 双进程2线程 基准 | 278.7 | 138.3 | 54.0 | 0 |
| 单进程2线程 | 237.1 | 117.8 | 51.3 | 0 |
| 双进程1线程 | 122.8 | 136.9 | 54.2 | 0 |
| 双进程4线程 | 307.9 | 137.4 | 65.8 | 0 |
| 在途上限8 | 300.9 | 142.6 | 30.1 | 0 |
| 检测输入640 | 262.2 | 165.1 | 63.3 | 0 |
| 特征模型INT8 | 265.1 | 132.7 | 58.4 | 0 |

CPU 统计由各进程累计 CPU 时间除以采样墙钟时间得到，采用“单核 100%”单位，因此多线程进程可以超过 100%。PSS 按近似一秒时间桶汇总主进程与 AI 进程，反映采样内存分摊，不等同于精确的峰值 RSS。事件写入队列损失计数用于检查统计是否完整。

基准双进程的采样PSS合计平均为 138.3 MiB，单进程为 117.8 MiB。完整21次运行共记录 8,644 个展示结果，统计到的请求错误合计为 0，日志队列损失计数最大为 0。双进程的额外内存与隔离收益需要结合故障恢复需求权衡。

电脑端另外保留 1,350 条模型计时，即五个模型或尺寸组合、三个线程数、三轮各 30 次记录。它有助于检查模型是否可执行和线程效应，但不含 Android 摄像头、Binder 和 UI，不与本节 FPS 混算。模型量化的特征差异通过配对输入记录，不能只报告体积降低而省略输出变化。

| 公开样例 | 检测尺寸 | PAD分数 | INT8配对余弦 |
| --- | --- | --- | --- |
| image_T1.jpg | 320 | 0.99945 | 0.98682 |
| image_T1.jpg | 640 | 0.99966 | 0.98682 |
| image_F1.jpg | 320 | 0.00185 | 0.98655 |
| image_F1.jpg | 640 | 0.00713 | 0.97830 |

## 6.6 I/O 时序与系统跟踪

应用在转换和模型调用处写入 Trace 切片，系统跟踪同时采集调度、Binder 和进程信息。通过 request_id 配对 JSONL，可以计算一帧从回调到转换、投递、AI 开始、AI 结束和 UI 应用的时间位置。系统跟踪用于解释线程何时运行或等待，应用事件用于关联业务请求。

| 系统跟踪观测 | 实际记录 |
| --- | --- |
| 应用Trace切片 | 306 |
| 应用线程调度片段 | 30645 |
| 应用Binder相关切片 | 4325 |
| 跟踪时长 | 11.999 s |

| 线程与TID | Running累计 ms | Runnable累计 ms |
| --- | --- | --- |
| edu.swu.facelab / 17674 | 811.9 | 1243.4 |
| camera-analysis / 18028 | 3008.2 | 1246.8 |
| ai-service / 18496 | 2742.2 | 2208.0 |

Trace 中存在多个名称同为 ai-service 的不同 TID；FaceLab.infer 切片对应的 TID 才是业务消费者，其余线程来自模型会话的内部线程池。三个独立 ORT Session 各自保留工作线程，模型串行调用不等于进程内只有一条计算线程。Running 表示实际占用 CPU，Runnable 表示已经就绪但尚未获得 CPU；两者分开统计，可以观察增加线程后的调度竞争。

![图6-4 代表性请求的阶段时序](figures/request-timeline.png){width=14.8cm}

代表性请求只展示一次实际执行的过程，整体结论仍依据重复实验的分布。时序分析发现，优化前转换阶段曾成为主要开销；批量复制之后，模型执行、调度和 JPEG 路径的相对占比上升。这说明优化应依据整条链路的证据持续调整，而不只比较模型文件大小。


# 7 构建部署与实验复现

## 7.1 工程与模型资产

交付工程包含 Gradle Wrapper、app 业务模块、ui-driver 外部测试模块、模型准备脚本、测试代码和实验分析脚本。APK 自带四个 ONNX 资产，首次运行无需下载模型。模型文件采用哈希清单管理，源代码与配置保留实际 Git 提交历史，构建缓存和临时模拟器磁盘不进入交付包。

模型来源与许可证记录在 models-manifest.json、THIRD_PARTY_NOTICES.md 和 licenses 目录。SCRFD 预训练权重与 EdgeFace 权重具有相应的研究或非商业使用条件，课程使用保留出处，不把这些资产作为可任意商用的自研权重。MiniFASNet 样例图另有来源和文件哈希，用于复现摄像头回放及接口测试。

| 目录或文件 | 用途 |
|---|---|
| app/src/main | Android业务代码、布局资源和模型 |
| app/src/test | 纯Java逻辑测试 |
| app/src/androidTest | Android模型、IPC、加密与转换测试 |
| ui-driver | 外部UI自动化工具，普通使用不必安装 |
| tools | 模型准备、日志采集和统计 |
| evidence/host | Windows模型导出和数值输入计时 |
| evidence/emulator | Android原始事件、截图、测试、统计和Trace |
| docs | 架构、协议、测量和运行说明 |

## 7.2 构建和安装

在 Android Studio 中打开工程，配置 Java 17 与 Android SDK 35。Windows 命令行也可以使用 Wrapper 构建；推荐使用英文短路径，避免工具对子进程字符编码处理不一致。构建命令如下。

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug assembleDebugAndroidTest
```

构建完成后，业务安装包位于 app/build/outputs/apk/debug/app-debug.apk。安装命令指定 ADB 序列号，避免电脑同时连接多个设备时装到错误目标。

```powershell
adb -s emulator-5554 install -r app-debug.apk
adb -s emulator-5554 shell am start -W -n edu.swu.facelab/.ui.MainActivity
```

APK 检查包括签名有效性、压缩包内 ONNX 哈希、ABI 清单和 16 KB 对齐。它包含 arm64-v8a、armeabi-v7a、x86 和 x86_64 本地库，模拟器使用 x86_64；实体手机使用其支持的 ABI。安装成功以后，仍应在目标设备上完成摄像头权限与运行验证。

## 7.3 模拟器启动与可视化

官方模拟器可以在电脑上显示 Android 窗口，也可以无窗口运行，二者执行相同 Android 应用。开发测试采用无窗口模式以便自动采集屏幕，交付脚本提供有窗口启动方式。指定 AVD、CPU、内存、图形后端和固定前摄图像后，可以重建本文的软件测试环境。

```powershell
emulator -avd FaceLab_API35 -memory 4096 -cores 4 -gpu swiftshader `
  -camera-front imagefile:<公开样例的绝对路径> -camera-back none `
  -no-snapshot -no-boot-anim
```

HBuilderX 可通过其运行设备列表连接 ADB 已识别的模拟器，但本项目无需转换为 uni-app。原生源码继续使用 Gradle 构建，设备运行和截图由同一 Android 系统提供。项目文档给出本机 SDK 与 AVD 的路径，以及设备检测、启动、安装和日志导出的操作入口。

## 7.4 自动化测试与数据分析

纯 Java 测试在 Gradle 中执行；Android 测试需要安装业务 APK 和测试 APK，然后由 AndroidJUnitRunner 运行。测试生成的转换计时、公开样例结果及日志保存在应用私有目录，通过本应用的 run-as 权限导出。

```powershell
adb -s emulator-5554 shell am instrument -w -r `
  edu.swu.facelab.test/androidx.test.runner.AndroidJUnitRunner
python tools/analyze_events.py evidence/emulator/matrix/events `
  --output evidence/emulator/matrix-summary.json
```

每个对照配置先固定参数，再预热、记录和导出。统计脚本按 run_id 选择开始与结束时间之间的结果，并分配置汇总。缺少结束标记的运行被单独列出，不合并进完整实验。原始数据仍保留，因此表格可以重新计算，不依赖人工抄写截图中的瞬时数字。

## 7.5 实体手机现场操作

手机接入后复用同一个 APK、同一日志字段和同一统计脚本。允许前置摄像头后检查框点与镜像，使用同意参与者注册、匹配、删除，并分别采集已知、未知、真人、打印照片和屏幕回放片段。记录手机型号、系统、光照、距离与热状态，在固定协议下校准阈值并测量误判；模拟器回放数据保持独立目录。

现场演示可按“框点预览、身份注册、未知拒识、活体场景、系统页、服务故障恢复、实验记录”顺序展开。性能对照沿用七配置协议，比较线程、进程、背压和模型变体。实体手机的结果补入同一报告数据结构，保持软件验证与现场成像结果可追溯。

# 8 问题分析与实验总结

## 8.1 从模型部署转向完整流水线

最初的电脑预检说明模型可以导出并执行，但不能暴露 Android 摄像头表面的生命周期问题。模拟器将实际 CameraX、Binder、Keystore 和 UI 串联后，才发现快速切页时 SurfaceRequest 超时、横屏布局挤压预览以及图像转换占用较多时间。这些问题分别属于框架资源寿命、界面尺寸适配和输入处理效率，均不在单个模型的输出精度范围内。

处理相机问题时，首先复现“启动后立即切系统页”的触发条件，再读取 CameraX 的超时日志，定位到 PreviewView 被设为 GONE。修改为保留采集表面后，用同样操作确认处理计数继续增长。修复针对资源依赖，而不是延迟几秒或反复重启摄像头来掩盖竞态。

## 8.2 同步设计对可靠性的作用

信号量的价值不仅在于正常情况下限制并发，也在于异常之后仍保持额度守恒。请求寿命中可能出现提交失败、无效输入、超时、服务断开和晚到结果，若每个分支直接调用 release，很容易重复归还；如果某个分支遗漏，又会逐渐耗尽额度。Lease 将一次性归还集中到统一接口，使错误处理可以重复调用 close 而不破坏上限。

独立 AI 服务则把模型进程寿命与主界面分开。模拟器实际终止服务后，主进程仍可显示状态并重新绑定新服务。重新出现的人脸结果和变化后的 AI PID 共同说明恢复发生在真实进程层，而不是仅修改一个界面字符串。

## 8.3 对照实验的解释

线程数、量化和队列长度都存在适用条件。增加 ORT 线程会同时改变计算并行度与调度开销；较深队列可能提高忙碌程度，也会推迟旧帧返回；量化减少模型存储，仍可能在小矩阵上产生额外转换代价。本文采用一次改变一个因素和三轮重复，将这些因素拆开观察。

图像转换优化说明，在实时应用中寻找瓶颈需要覆盖输入到输出。即便三个模型都已轻量化，逐像素 Java 访问仍可能吞掉大部分时间。批量复制提高这一阶段效率后，其余阶段和操作系统调度对端到端时延的影响变得更明显，因此还需要同时报告平均值与尾部时延。

## 8.4 实验完成情况

FaceLab 已形成可以构建和安装的原生 Android 工程，三类模型在 Android 内实际执行，单进程与双进程均可配置，线程、IPC、信号量与 I/O 具有运行时观测入口。模拟器完成交互与故障恢复测试，配置对照保存完整原始事件，报告和汇报图表由这些记录生成。所有代码和辅助工具按真实开发过程保留版本记录，便于后续学习时逐模块定位实现。

后续工作集中于实体手机的场景验证：补齐真人、打印与屏幕攻击数据，校准身份和活体阈值，记录手机的资源与温控表现。固定样例的重复回放不能替代这些条件；已有工程、自动化脚本和统计协议可直接支持后续测量。

# 参考文献

[1] 张凤运. 《操作系统》综合实验要求，2026年秋季学期. 课程实验材料.

[2] DCloud. 运行 App 到手机或模拟器. https://uniapp.dcloud.io/tutorial/run/run-app.html . 访问日期：2026-11-05.

[3] Android Developers. Start the emulator from the command line. https://developer.android.com/studio/run/emulator-commandline . 访问日期：2026-11-05.

[4] InsightFace. SCRFD and buffalo_sc model resources. https://github.com/deepinsight/insightface/tree/master/detection/scrfd . 访问日期：2026-11-05.

[5] EdgeFace authors. EdgeFace lightweight face recognition. https://github.com/otroshi/edgeface . 访问日期：2026-11-05.

[6] MiniVision. Silent-Face-Anti-Spoofing. https://github.com/minivision-ai/Silent-Face-Anti-Spoofing . 访问日期：2026-11-05.

[7] Android Developers. Processes and threads overview; Bound services. https://developer.android.com/guide/components/processes-and-threads ; https://developer.android.com/develop/background-work/services/bound-services . 访问日期：2026-11-05.

[8] Android Developers. CameraX image analysis; PreviewView. https://developer.android.com/media/camera/camerax/analyze ; https://developer.android.com/reference/androidx/camera/view/PreviewView . 访问日期：2026-11-05.

[9] ONNX Runtime. Thread management and model quantization. https://onnxruntime.ai/docs/performance/tune-performance/threading.html ; https://onnxruntime.ai/docs/performance/model-optimizations/quantization.html . 访问日期：2026-11-05.

[10] Perfetto. Recording traces on Android. https://perfetto.dev/docs/quickstart/android-tracing . 访问日期：2026-11-05.

# 附录 A 核心实现与源码索引

下列代码摘自交付工程，展示同步与图像转换的完整核心实现。模型、IPC、界面和持久化的完整源码位于 app/src/main/java/edu/swu/facelab；表中的入口将报告原理对应到实际方法，便于继续学习和复现。

| 学习内容 | 文件与入口 |
|---|---|
| 模型加载和推理 | model/FaceEngine.java：构造方法、infer、detect |
| 关键点对齐与相似度 | core/Geometry.java：similarity、normalize、cosine |
| 活体连续帧判定 | core/LiveWindow.java：update、reset |
| 客户端与超时 | ipc/InferenceClient.java：reserve、submit、receive、disconnect |
| 服务端消息 | ipc/InferenceService.java：handle、worker执行器 |
| 相机与页面 | ui/MainActivity.java：startCamera、display、onStart、onStop |
| 模板持久化 | storage/TemplateStore.java：register、load、save、delete |
| 事件与资源 | telemetry/EventLog.java：event、resource、close |

## A.1 在途许可完整实现

```java
package edu.swu.facelab.core;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Process-local semaphore. Binder requests carry the granted work to :ai. */
public final class AdmissionGate {
  private final Semaphore permits;
  public final int capacity;
  public final AtomicLong accepted = new AtomicLong();
  public final AtomicLong dropped = new AtomicLong();

  public AdmissionGate(int capacity) {
    if (capacity < 1 || capacity > 8) throw new IllegalArgumentException("capacity 1..8");
    this.capacity = capacity;
    permits = new Semaphore(capacity, true);
  }

  public Lease tryAcquire() {
    if (!permits.tryAcquire()) {
      dropped.incrementAndGet();
      return null;
    }
    accepted.incrementAndGet();
    return new Lease();
  }

  public int available() {
    return permits.availablePermits();
  }

  public int inFlight() {
    return capacity - available();
  }

  public final class Lease implements AutoCloseable {
    private final AtomicBoolean released = new AtomicBoolean();

    @Override
    public void close() {
      if (released.compareAndSet(false, true)) permits.release();
    }
  }
}
```

## A.2 图像转换完整实现

```java
package edu.swu.facelab.camera;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import androidx.camera.core.ImageProxy;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

public final class FrameConverter {
  private FrameConverter() {}

  public static byte[] jpeg(ImageProxy image) {
    ImageProxy.PlaneProxy plane = image.getPlanes()[0];
    Bitmap raw =
        rgbaBitmap(
            plane.getBuffer(),
            image.getWidth(),
            image.getHeight(),
            plane.getPixelStride(),
            plane.getRowStride());
    Rect crop = image.getCropRect();
    Matrix rotation = new Matrix();
    rotation.postRotate(image.getImageInfo().getRotationDegrees());
    Bitmap upright =
        Bitmap.createBitmap(raw, crop.left, crop.top, crop.width(), crop.height(), rotation, true);
    if (raw != upright) raw.recycle();
    int longest = Math.max(upright.getWidth(), upright.getHeight());
    Bitmap small =
        longest > 640
            ? Bitmap.createScaledBitmap(
                upright,
                Math.max(1, upright.getWidth() * 640 / longest),
                Math.max(1, upright.getHeight() * 640 / longest),
                true)
            : upright;
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    small.compress(Bitmap.CompressFormat.JPEG, 90, output);
    if (small != upright) small.recycle();
    upright.recycle();
    byte[] data = output.toByteArray();
    if (data.length > 400_000) throw new IllegalArgumentException("Frame exceeds IPC budget");
    return data;
  }

  /** Decode CameraX RGBA bytes while respecting row padding and buffer position. */
  public static Bitmap rgbaBitmap(
      ByteBuffer source, int width, int height, int pixelStride, int rowStride) {
    if (width <= 0 || height <= 0 || pixelStride < 4 || rowStride < (long) width * pixelStride)
      throw new IllegalArgumentException("Invalid RGBA layout");
    ByteBuffer bytes = source.duplicate();
    int base = bytes.position();
    long required = (long) (height - 1) * rowStride + (long) (width - 1) * pixelStride + 4;
    if (required > bytes.remaining()) throw new IllegalArgumentException("Incomplete RGBA plane");
    if (pixelStride == 4) {
      Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
      bitmap.setHasAlpha(false);
      if (rowStride == width * 4) {
        bytes.limit(base + Math.multiplyExact(Math.multiplyExact(width, height), 4));
        bitmap.copyPixelsFromBuffer(bytes);
      } else {
        byte[] packed = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
        for (int y = 0; y < height; y++) {
          bytes.position(base + y * rowStride);
          bytes.get(packed, y * width * 4, width * 4);
        }
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(packed));
      }
      return bitmap;
    }
    int[] colors = new int[width * height];
    for (int y = 0; y < height; y++)
      for (int x = 0; x < width; x++) {
        int offset = base + y * rowStride + x * pixelStride;
        int r = bytes.get(offset) & 255,
            g = bytes.get(offset + 1) & 255,
            b = bytes.get(offset + 2) & 255;
        colors[y * width + x] = 0xff000000 | (r << 16) | (g << 8) | b;
      }
    return Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888);
  }
}
```

## A.3 Android 异常路径回归测试

```java
package edu.swu.facelab;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.ipc.InferenceClient;
import edu.swu.facelab.telemetry.EventLog;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ClientRecoveryTest {
  @Test
  public void malformedFrameReleasesPermitAndNextRequestSucceeds() throws Exception {
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    ArrayBlockingQueue<Object> replies = new ArrayBlockingQueue<>(8);
    InferenceClient[] holder = new InferenceClient[1];
    try (EventLog log = new EventLog(context, "client-test")) {
      InstrumentationRegistry.getInstrumentation()
          .runOnMainSync(
              () ->
                  holder[0] =
                      new InferenceClient(
                          context,
                          RunConfig.defaults(),
                          log,
                          new InferenceClient.Listener() {
                            @Override
                            public void onState(String state, int pid) {
                              if (pid > 0) replies.offer("ready");
                            }

                            @Override
                            public void onResult(Bundle result) {
                              replies.offer(result);
                            }

                            @Override
                            public void onError(String error) {
                              replies.offer("error:" + error);
                            }
                          }));
      InferenceClient client = holder[0];
      try {
        assertEquals("ready", replies.poll(30, TimeUnit.SECONDS));
        InferenceClient.Ticket bad = client.reserve();
        assertNotNull(bad);
        client.submit(bad, new byte[] {1, 2, 3}, SystemClock.elapsedRealtimeNanos(), 0);
        Object error = replies.poll(10, TimeUnit.SECONDS);
        assertTrue(String.valueOf(error).startsWith("error:"));
        assertEquals(1, client.gate.available());
        assertEquals(0, client.gate.inFlight());
        bad.close();
        assertEquals(1, client.gate.available());
        Bitmap bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bytes);
        bitmap.recycle();
        InferenceClient.Ticket valid = client.reserve();
        assertNotNull(valid);
        client.submit(valid, bytes.toByteArray(), SystemClock.elapsedRealtimeNanos(), 0);
        Object result = replies.poll(10, TimeUnit.SECONDS);
        assertTrue(result instanceof Bundle);
        assertEquals(0, ((Bundle) result).getInt("face_count"));
        assertEquals(1, client.gate.available());
        assertEquals(1, client.errors.get());
      } finally {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(client::close);
      }
    }
  }
}
```

# 附录 B 原始数据与复核入口

模型数值对照位于 evidence/host/model-preflight.json，逐次主机计时位于 model-timings.csv。Android 对照实验位于 evidence/emulator/matrix/events，runs.json 记录各轮配置、记录编号与进程；matrix-summary.json 和 CSV 保存重新计算的统计结果。conversion-baseline.csv 与 conversion-optimized.csv 保存分阶段计时。

界面证据位于 evidence/emulator/screenshots，ui-checks.json 保存实际流程断言。Android 测试完整输出、公开样例来源与系统跟踪分别保存在同一证据目录下的对应文件。交付清单记录 APK、报告、PPT 及源码文件哈希，解压后可以核对文件是否完整。
