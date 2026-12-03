# M5 · Code-to-Mesh：LLM 代码 3D 建模引擎验收报告

2026-12-03 在 Windows `Pico_Emulator_6_3`（PICO OS 6.3.0 `x86_64`，Spatial SDK 6.3.4，RTX 4070 Laptop GPU，ANGLE / Vulkan 后端）上完成 Milestone 5「Code-to-Mesh：端侧安全沙盒代码 3D 建模与双管线同源渲染」开发与全流程验收。

---

## 1. 自由曲面几何内核与安全沙盒编译器

- **几何内核与数据模型**（[FilmSet.kt](../../../app/src/main/java/com/lensstage/app/domain/FilmSet.kt)、[CodeCad.kt](../../../app/src/main/java/com/lensstage/app/domain/CodeCad.kt)、[MeshPrimitives.kt](../../../app/src/main/java/com/lensstage/app/domain/MeshPrimitives.kt)）：
  - `Model.CodeMesh(title, code, parts)` 支持基于 `title + code` 的等价对比，避免列表刷新引发抖动或重复构建。
  - 纯 Kotlin 实现自由曲面网格生成：`extrude`（支持任意凹凸简单 2D 多边形的 Ear-Clipping 耳切法三角化 + 硬边侧壁）、`lathe`（`(r, y)` 绕 Y 轴 360° 旋转曲面与平滑法线/自动封盖）、`tube`（基于 Parallel Transport / Bishop Frame 的 3D 管状扫掠，共线段与拐角零 `NaN`），以及 `box / cylinder / cone / sphere / torus`。
  - `MeshCollector` 沿 4×4 矩阵栈完成顶点与逆转置法线变换（负行列式自动翻转三角形绕序），按材质合批并将模型最低点自动对齐 `y = 0`。
- **端侧安全沙盒脚本引擎**（[CodeCadEngine.kt](../../../app/src/main/java/com/lensstage/app/domain/CodeCadEngine.kt)）：
  - 零外部依赖词法分析 + 递归下降解析器 + AST 执行器，支持 `let`、算术与数学函数（`sin/cos/tan/abs/sqrt/min/max/floor/ceil/pow/clamp/rad/deg/PI/append`）、`if/else`、`for (i in a..b | a..<b)`、`translate / rotate / scale / mirror("x"|"z") / radial(count, radius)`、`material(r, g, b, emissive?)` 及全套造型原语。
  - 安全熔断上限：步数 `20,000`、作用域深度 `24`、总顶点数 `18,000`、总三角面数 `32,000`。

---

## 2. 双管线 1:1 渲染、LLM 代码生成与 MR「AI 造物」面板

- **PICO ECS 与 Plan B 同源渲染**：
  - [FilmSetRenderer.kt](../../../app/src/main/java/com/lensstage/app/render/FilmSetRenderer.kt) 通过 SDK 官方 `MeshModel` + `MeshResource.createWithMeshModel` + `BoundingBox` 生成原生 3D 实体并挂载动态阴影、MR 碰撞体与 `InteractableComponent`；删除或对话改模替换时立即安全 `close()` 旧 `MeshResource`。
  - [GuideGeometry.kt](../../../app/src/main/java/com/lensstage/app/render/GuideGeometry.kt) 将 `MeshPart` 缓存上传为 GLES 3.0 VAO/VBO/EBO 并及时回收旧缓冲，保持 Plan B 白模与原生片场 1:1 像素与阴影对齐。
- **LLM 代码客户端与 4 个高能示范作品**（[CodeCadClient.kt](../../../app/src/main/java/com/lensstage/app/ai/CodeCadClient.kt)）：
  - 复用同一 `AiSettings`（`20,000 ms` 超时、`max_tokens = 2048`），支持 `generate`（编译报错自动触发 **1 次自修复重试**）与 `refine`（基于选中源码增量改模）。
  - 内置 4 套全部走真实编译器生成的高精作品：`螺旋旋转楼梯`、`飞檐灯笼古亭`、`复古咖啡机车`、`赛博霓虹鸟居`。
- **MR「AI 造物」面板**（[CodeCadPanel.kt](../../../app/src/main/java/com/lensstage/app/ui/CodeCadPanel.kt)、[DirectorPanel.kt](../../../app/src/main/java/com/lensstage/app/ui/DirectorPanel.kt)、[LensStageStore.kt](../../../app/src/main/java/com/lensstage/app/state/LensStageStore.kt)）：支持顶栏切入「AI 造物」、一键空投示范、新建/对话改模切换，以及可折叠源码与实时 `顶点数 · 三角面 · 批次 · ms` 编译指标展示。

| MR 飞檐灯笼古亭（2,684 顶点 · 2,536 面 · 49.00 ms + 源码） | MR 复古咖啡机车（2,643 顶点 · 3,304 面 · 20.67 ms） |
|---|---|
| ![MR 飞檐灯笼古亭与代码面板](mr-codecad-pavilion.png) | ![MR 复古咖啡机车自由曲面模型](mr-codecad-cafe-racer.png) |

| VR 1:1 代码模型与聚光灯投影 | Plan B 实拍白模图（42.16 ms · 1:1 对齐） |
|---|---|
| ![VR 1:1 飞檐古亭与机车光影](vr-codecad-stage.png) | ![Plan B 白模图与投影精确对齐](planb-codecad.png) |

---

## 3. 测试与稳定性数据汇总

- **纯 JVM 单元测试**（`.\gradlew.bat testDebugUnitTest --offline --console=plain`）：**35 / 35 全部通过**（`CameraMotionTest` 7、`FilmSetMathTest` 3、`M2CoreUnitTest` 5、`M4ACoreUnitTest` 7、`M4BCoreUnitTest` 4、`M5CodeCadUnitTest` 6、`SoundSynthTest` 1、`StoryboardExportTest` 2）。
- **Android 设备端替身测试**（`am instrument -w -e class com.lensstage.app.M5CodeCadClientTest,com.lensstage.app.M4BVideoClientTest,com.lensstage.app.M2ClientsTest`）：**9 / 9 全部通过**（含 `CodeCadClient` 编译错自修复、`refine` 对话改模与无 Key 离线降级）。
- **Plan B 离屏快门实测**（同时承载 `飞檐灯笼古亭` + `复古咖啡机车` + 开场布景）：
  - `LensStageGuide: png=guide-01b79169-d294-4572-aa0d-3ca982e2a54d.png lens=24 ms=42.159461 bytes=95521`（**42.16 ms < 100 ms**）。
- **5 轮多模型创建/删除压力测试**：同进程（`pid 4145`）连续空投 5 轮示范模型并删除 5 次，`FATAL_COUNT = 0`，`dumpsys meminfo com.lensstage.app` 记录 `TOTAL PSS = 278,703 KB`（`Native Heap = 57,916 KB`，无显存/原生内存泄漏）。
