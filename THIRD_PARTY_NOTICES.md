# 第三方模型与组件

本交付用于非商业课程研究。原始应用代码与以下第三方模型、组件分别保留其权利和许可，不将一个项目的代码许可套用到另一个模型的权重。

| 内容 | 来源及条件 | 本项目处理 |
|---|---|---|
| SCRFD-500M-KPS权重 | InsightFace Model Zoo说明所有模型限非商业研究 | 从官方buffalo_sc包提取det_500m.onnx，未重新训练，作为scrfd_500m.onnx打包 |
| EdgeFace-XXS权重 | Idiap官方模型卡标注CC BY-NC-SA 4.0 | 导出FP32 ONNX，并对MatMul/Gemm做动态INT8量化；转换不代表作者背书 |
| EdgeFace推理源码 | otroshi/edgeface，BSD 3-Clause | 下载backbones供转换，保留原许可；缓存不进入最终源包 |
| MiniFASNetV2 | minivision-ai/Silent-Face-Anti-Spoofing，Apache 2.0 | 官方2.7_80x80_MiniFASNetV2权重导出opset17，不使用云端或商业SDK |
| ONNX Runtime 1.22.0 | Microsoft，MIT | Android AAR，CPU后端，原生库随APK分发 |
| CameraX及AndroidX | Android Open Source Project，Apache 2.0 | 摄像头、生命周期与原生Activity支持 |
| Gradle Wrapper | Gradle，Apache 2.0 | 固定Gradle 8.9及官方发行包SHA-256 |

EdgeFace作者：Anjith George、Christophe Ecabert、Hatef Otroshi Shahreza、Ketan Kotwal、Sébastien Marcel，Idiap Research Institute，2024。论文：EdgeFace: Efficient Face Recognition Model for Edge Devices，IEEE T-BIOM，2024。

权重与源码来源：

- InsightFace：https://github.com/deepinsight/insightface/tree/master/model_zoo
- 模型包：https://github.com/deepinsight/insightface/releases/download/v0.7/buffalo_sc.zip
- EdgeFace推理：https://github.com/otroshi/edgeface
- EdgeFace官方权重卡：https://huggingface.co/Idiap/EdgeFace-XXS
- EdgeFace权重许可：https://creativecommons.org/licenses/by-nc-sa/4.0/
- MiniFASNet：https://github.com/minivision-ai/Silent-Face-Anti-Spoofing
- ONNX Runtime：https://github.com/microsoft/onnxruntime
- AndroidX：https://android.googlesource.com/platform/frameworks/support/

`licenses/`保留模型相关许可文本和说明。`models-manifest.json`记录实际下载来源与SHA-256，转换脚本在清单存在时验证已锁定上游文件，拒绝静默接收权重变化。量化变体是本工程生成的修改版本，继续保留权重的来源与非商业共享条件。
