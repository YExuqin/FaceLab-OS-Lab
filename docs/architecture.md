# 系统结构

## 进程与线程

主进程由Android启动Activity，负责界面、前摄、模板和工作额度。manifest中 `android:process=":ai"` 让Android启动独立推理服务进程。绑定使用Messenger封装Binder，不是socket或普通对象跨进程调用。

主进程的UI线程只做状态、绘制和交互。`camera-analysis`单线程执行RGBA读取、裁剪、旋转和JPEG编码。`ai-local`或服务进程的`ai-service`单线程依次处理请求。每个ORT Session的intra-op线程数可选1/2/4，inter-op固定1。`template-storage`负责Keystore和文件，`evidence-writer-*`负责有界异步日志。

```mermaid
flowchart TB
  subgraph P[主应用进程]
    C[CameraX 分析回调] --> S[Semaphore.tryAcquire]
    S -->|无额度| D[立即丢弃并关闭 ImageProxy]
    S -->|取得额度| J[裁剪 旋转 JPEG]
    J --> I[InferenceClient 请求ID与5秒超时]
    I -->|单进程| L[ai-local 三模型]
    R[结果 幂等归还许可] --> U[活体稳定与身份门控]
    U --> V[主线程状态与覆盖层]
    U --> T[本地加密模板匹配]
  end
  subgraph A[独立 ai 服务进程]
    B[Messenger Binder 回调] --> Q[最多8项队列]
    Q --> W[ai-service SCRFD PAD EdgeFace]
  end
  I -->|双进程 Binder| B
  W -->|Bundle 结果| R
  L --> R
```

## 请求与许可的寿命

`AdmissionGate.Lease`用AtomicBoolean保证成功、异常、超时和晚到结果并发归还时只释放一次。处理帧必须在finally中关闭ImageProxy。超时后客户端停止接受旧服务请求，独立服务通过私有取消协议终止自身并重连；单进程后端请求ORT RunOptions尽快终止，工作执行器仍限制实际推理为一个调用。单进程不能提供原生故障的进程隔离。

模型、输入Tensor、Result与Bitmap均有显式关闭或回收。配置变化和Activity退到后台时解除摄像头绑定、释放待返回许可、取消工作并关闭Session。下一次进入重新建立连接。模型加载错误、没有前摄和权限拒绝均有界面状态。

## I/O分层

```mermaid
flowchart LR
  H[摄像头硬件事件及驱动] --> HAL[Camera HAL 与系统服务]
  HAL --> X[CameraX Camera2]
  X --> CB[分析回调]
  CB --> TASK[任务与Binder投递]
  TASK --> AI[AI线程推理]
  AI --> UI[主线程更新]
```

应用可观测的是分析回调之后的事件和允许访问的系统Trace。普通App不实现硬件中断服务程序，也不将回调命名为IRQ处理函数。Camera硬件时间戳单独保存；未确认设备时钟源前不直接减去该时间戳计算延迟。跨进程用同一次系统启动的elapsedRealtimeNanos。

`ui_display`表示结果状态已经应用到UI，并不保证该时刻像素已实际呈现在屏幕上。`ui_frame_gap`统计Choreographer回调超过32ms的间隔，作为应用级卡顿提示，最终应与Perfetto/gfxinfo对照。应用排队顺序不等于Linux调度策略。

## 模型与数据

SCRFD输出框和5点。关键点通过相似变换将识别图像对齐至112×112。PAD按上游做法跑两路上下文裁剪：2.7倍与4.0倍各一张80×80，分别送入MiniFASNetV2与MiniFASNetV1SE，两路概率取平均，并要求两路一致才判真人。人脸在原图中过大时4.0倍窗口会被画面边界截断，第二路证据随即失效，界面报「请退后」而不是给真人结论。每张人脸都执行活体与特征，身份的展示与注册由连续多帧的活体结论门控。无脸时不执行识别/活体，也不沿用之前的身份状态。

模型资产在APK内。模板保存在私有加密文件中，特征仅通过本地内存或私有Binder返回，默认日志没有姓名、照片和向量。每条日志含角色、PID、TID、线程名、请求ID及单调时间戳。相同请求可串起帧到达、转换、发送、服务接收、推理和UI状态更新。
