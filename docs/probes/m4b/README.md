# M4B · 建筑片场 DSL v2、白模↔剧照对比滑块与 Seedance 5 秒动态片花验收报告

2026-12-03 在 Windows `Pico_Emulator_6_3`（PICO OS 6.3.0 `x86_64`，Spatial SDK 6.3.4，RTX 4070 Laptop GPU，ANGLE / Vulkan 后端）上完成 Milestone 4B（方案 X）全流程开发、测试与实测验收。

---

## 1. LLM 建筑片场 DSL v2 与柔化光束升级

- **扩展 `Primitive` 材质表达**：[FilmSet.kt](../../../app/src/main/java/com/lensstage/app/domain/FilmSet.kt) 与 [ProceduralBlueprint.kt](../../../app/src/main/java/com/lensstage/app/render/ProceduralBlueprint.kt) 新增 `color: V3?`（`0..1`）与 `emissive: Float`（`0..1`）。[FilmSetRenderer.kt](../../../app/src/main/java/com/lensstage/app/render/FilmSetRenderer.kt) 中 `emissive > 0.05f` 自动映射 `UnlitMaterial`，普通件映射带点缀色 `PhysicallyBasedMaterial(roughness=0.84f)`；[GuideGeometry.kt](../../../app/src/main/java/com/lensstage/app/render/GuideGeometry.kt) 与 [GuideRenderer.kt](../../../app/src/main/java/com/lensstage/app/render/GuideRenderer.kt)（Plan B）同步支持轻微点缀色调与灯箱自发光。
- **6 种参数化建筑片场宏**：`ProceduralBlueprint.decode` 原生支持展开 `stairs`（多级阶梯）、`railing`（护栏）、`neon_sign`（金属边框+双面霓虹灯箱）、`archway`（双柱门框/拱门）、`booth`（港风卡座+餐桌）、`lantern_post`（复古灯柱/吊灯），严格校验范围与 256 节点预算。[SceneBlueprintClient.kt](../../../app/src/main/java/com/lensstage/app/ai/SceneBlueprintClient.kt) 同步更新多模态布景提示词，[DirectorPanel.kt](../../../app/src/main/java/com/lensstage/app/ui/DirectorPanel.kt) `建筑` 栏提供一键投放快捷入口（阶梯台 / 霓虹牌 / 护栏 / 卡座）。
- **三套差异化离线片场**：彻底重写 [rain.json](../../../app/src/main/assets/blueprints/rain.json)（窄石阶 + 天台护栏 + 青/橙双色霓虹灯箱）、[neon.json](../../../app/src/main/assets/blueprints/neon.json)（港风红酒红卡座 + 红/绿霓虹牌 + 复古暖吊灯）与 [sun.json](../../../app/src/main/assets/blueprints/sun.json)（山城宽石阶 + 矮石栏杆 + 街角灯柱）。
- **聚光灯体积光束纵向渐隐**：`FilmSetRenderer.ensureBeamTexture()` 程序化生成纵向渐隐 Alpha 贴图，灯口柔亮、底缘自然衰减至 0，消除锥体硬边感。

| 雨夜侦探（11 件 · 霓虹箱+护栏+对比滑块） | 暖阳手绘（9 件 · 宽石阶+栏杆+5s 动态预演） |
|---|---|
| ![雨夜侦探片场与对比滑块](scene-rain.png) | ![暖阳手绘片场与动态片花预演](scene-sun.png) |

| 暖霓虹 MR（10 件 · 卡座+红绿霓虹+吊灯） | 暖霓虹 VR（1:1 沉浸视角 + 柔化渐隐光束） |
|---|---|
| ![暖霓虹片场 MR 沙盘](scene-neon.png) | ![暖霓虹 VR 1:1 视角与柔化渐隐光束](vr-neon-dsl.png) |

---

## 2. 分镜墙「白模 ↔ 剧照」对比滑块 & Seedance 5 秒动态片花

- **「白模 ↔ 剧照」实时对比滑块**（[StoryboardPanel.kt](../../../app/src/main/java/com/lensstage/app/ui/StoryboardPanel.kt)）：同一 16:9 画幅内叠放 Plan B 白模（左）与电影剧照（右），支持手指/鼠标水平拖动薄荷色滑块或点击切换分界，直观核验 1:1 构图与光影方向对齐。
- **火山方舟 Seedance 5 秒异步片花 + 空间安全播放**（[ArkTransport.kt](../../../app/src/main/java/com/lensstage/app/ai/ArkTransport.kt)、[VideoGeneratorClient.kt](../../../app/src/main/java/com/lensstage/app/ai/VideoGeneratorClient.kt)、[BlueprintPanel.kt](../../../app/src/main/java/com/lensstage/app/ui/BlueprintPanel.kt)、[FilmProduction.kt](../../../app/src/main/java/com/lensstage/app/state/FilmProduction.kt)、[StoryboardExporter.kt](../../../app/src/main/java/com/lensstage/app/state/StoryboardExporter.kt)）：
  - 全链路复用同一 `AiSettings` Base URL 与 API Key，新增 `video = "doubao-seedance-2-5-260628"` 配置项。
  - `POST contents/generations/tasks` 提交（支持首帧单图及首尾帧双图，720p · 5s · adaptive），每 3 秒轮询 `GET contents/generations/tasks/{id}` 并下载 MP4 持久落盘，分镜包导出自动附带 `cinema_clip.mp4`。
  - 真实 MP4 采用 `AndroidView` + `TextureView + MediaPlayer` 空间安全渲染并严格随生命周期释放；无 Key 或离线时秒级平滑切换至纯 Compose 5 秒运镜预演动画。

| 分镜墙「白模 ↔ 剧照」对比滑块 | 分镜墙「5 秒动态片花」播放态 |
|---|---|
| ![白模与剧照对比滑块](storyboard-compare.png) | ![5 秒离线动态预演播放界面](storyboard-video.png) |

---

## 3. Plan B 白模图核验、测试数据与稳定性

- **DSL v2 白模实拍核验**（VR `暖霓虹` 场景 Shot 28）：

![DSL v2 暖霓虹片场 Plan B 白模图（44.38 ms）](planb-dsl-v2.png)

  - `LensStageGuide: png=guide-a93759e3-3b25-43af-b573-b5f1ae50413e.png lens=24 ms=44.381314 bytes=84369`（耗时 **44.38 ms < 100 ms**，卡座、百叶墙、复古暖吊灯、双面霓虹灯箱自发光亮度及人物阴影 1:1 清晰呈现，无辅助光束、地格与天幕污染）。
- **纯 JVM 单元测试**（`.\gradlew.bat testDebugUnitTest --offline --console=plain`，最终编辑后运行）：**29 / 29 全部通过**（`CameraMotionTest` 7、`FilmSetMathTest` 3、`M2CoreUnitTest` 5、`M4ACoreUnitTest` 7、`M4BCoreUnitTest` 4、`SoundSynthTest` 1、`StoryboardExportTest` 2）。
- **Android 设备端测试**（`am instrument -w -e class com.lensstage.app.M4BVideoClientTest,com.lensstage.app.M2ClientsTest`）：**7 / 7 全部通过**（`M4BVideoClientTest` 2 项：`POST→poll→download` 落盘与无 Key / 超时离线降级；`M2ClientsTest` 5 项）。
- **连续多轮稳定性**：`pid 5076` 连续切换 3 套 DSL v2 片场、打开对比滑块与 5 秒动态片花、VR 切入收起并复测，进程无异常，`FATAL_COUNT = 0`，`dumpsys meminfo com.lensstage.app` 记录 `TOTAL PSS = 269,858 KB`（`Java Heap = 21,264 KB`，`Native Heap = 62,824 KB`）。
