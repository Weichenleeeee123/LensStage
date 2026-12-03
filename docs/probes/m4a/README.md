# M4A · 电影棚光学视觉与专业电影机取景器验收报告

2026-12-03 在 Windows `Pico_Emulator_6_3`（PICO OS 6.3.0 `x86_64`，Spatial SDK 6.3.4，RTX 4070 Laptop GPU，ANGLE / Vulkan 后端）上完成 Milestone 4A「发布会质感升级」开发、25 项纯 JVM 单测与模拟器全流程实测验收。

---

## 1. 架构隔离：`stageSet` 与 `stageGuides` 严格分流

在 [FilmSetRenderer.kt](../../../app/src/main/java/com/lensstage/app/render/FilmSetRenderer.kt) 中，将 `world` 拆分为两个同级子节点：
- **`stageSet`**：仅挂载地面平台（前 2 块 `studioSurfaces`，与 [GuideGeometry.kt](../../../app/src/main/java/com/lensstage/app/render/GuideGeometry.kt) 同步统一去掉第 3 面 `z=-7` 背墙）、补光、全部 `prop-*` 实体与 `SpotLightComponent`。`Viewfinder` 的 `SceneCaptureComponent` 通过 `INCLUDE_RENDER_LIST_ONLY` 仅渲染 `stageSet`。
- **`stageGuides`**：挂载全部导演辅助视觉元素，不加入实时取景列表，也不进入 Plan B `GuideRenderer` GLES 渲染管线。

---

## 2. 电影工业片场视觉与 2048×1024 天幕升级

- **聚光灯体积光束与发光灯头**（`stageGuides`）：每盏灯口挂载随 `Gel`（暖琥珀 / 冷青蓝 / 柔白）与亮度变化色彩的发光圆盘（`UnlitMaterial`），并沿局部 `-Z` 投射半透明锥形丁达尔光束（`MeshResource.createCone` + `BlendingMode.TRANSPARENT` + `depthWrite = false` + `CullingMode.NONE`，透明度 `0.08–0.14` 随流明自适应，熄灯时自动隐藏）。
- **摄影棚地面尺度语言**：在 `5.15 m × 3.55 m` 台面表层绘制米制地格线（中心坐标轴高亮）、发光薄荷边框以及 3 处暗红 / 琥珀片场 **T 字站位贴**；当前选中资产通过 `Canvas` 程序化生成的薄荷绿光环标注，高空灯具同步在地面投影定位环并绘制垂直引导线。
- **MR 沙盘 3D 迷你摄影机与动态视锥线框**：仅在 Shared Space 沙盘模式（`!studio`）显示，经 `mrTableCameraPosition` 映射安全落位于沙盘前方安全台面（不裁边），随 `state.camera` 同步朝向/支架高度，并按 `cameraFrustum`（24 / 50 / 85 mm）动态开合四棱锥视锥线框。
- **3 套 2048×1024 360° VR 氛围天幕**（[tools/generate_skydomes.py](../../../tools/generate_skydomes.py) → `app/src/main/assets/sky/{rain,neon,sun}.jpg`）：
  - `rain.jpg`（39,594 B）：双层雨夜摩天大楼剪影 + 青蓝/暖橙失焦霓虹散景与斜向雨雾带。
  - `neon.jpg`（40,111 B）：90 年代港风夜景街景建筑群 + 红绿琥珀垂直霓虹招牌与散景光斑。
  - `sun.jpg`（56,931 B）：低对比度暖金黄昏蓝天 + 三层大气透视远山剪影 + 柔焦阳光云海。

![MR 沙盘片场视觉与布景闭环](mr-studio-table.png)

---

## 3. 专业电影机取景器、OSD 与空间排版收口

- **举起 / 收起取景框 + 2.39:1 宽银幕遮幅**（[LensStageStore.kt](../../../app/src/main/java/com/lensstage/app/state/LensStageStore.kt)、[Viewfinder.kt](../../../app/src/main/java/com/lensstage/app/render/Viewfinder.kt)）：
  - `StudioBar` 新增 `16:9 / 2.39:1` 画幅切换与 `收起取景 / 举起取景` 切换。收起时隐藏悬浮监视器及顶部 OSD 栏，提供无遮挡 1:1 沉浸片场视角；收起状态下按快门仍正常执行 Plan B 离屏抓拍，且 `2.39:1` 宽银幕语义同步写入中英文电影 Prompt 与导出包 JSON。
  - 监视器外框加入深色磨砂金属边框、内倒角细线、三分构图线、四角直角对焦角标、中心准星与可选 `2.39:1` 上下黑边遮幅。
- **顶部电影机 OSD 信息条**（[DirectorPanel.kt](../../../app/src/main/java/com/lensstage/app/ui/DirectorPanel.kt)、[HomeStage.kt](../../../app/src/main/java/com/lensstage/app/content/HomeStage.kt)）：在监视器上方以独立 `AttachmentPanel("osd")` 实时展示焦段、画幅（`16:9` / `2.39:1 SCOPE`）、`24fps`、风格标签及录制闪烁 `REC` 计时。
- **排版与手工布景闭环收口**（[Main.kt](../../../app/src/main/java/com/lensstage/app/Main.kt)、[StoryboardPanel.kt](../../../app/src/main/java/com/lensstage/app/ui/StoryboardPanel.kt)）：
  - 监视器尺寸精调为 `0.88 × 0.495 m`，右侧 `StoryboardPanel0` 宽度调至 `760.dp`、偏移加大至 `205.dp`，实测 VR 监视器外框与右侧分镜墙保留充足留白零碰边；运镜分镜底栏 6 按钮收紧间距并精简为「导出包」，全部按钮完整显示无裁切。
  - MR 资产台补齐「删除选中」（仅 `props.size > 1` 启用，1 件资产保护）与「重置片场」。

| VR 举起取景（2.39:1 SCOPE + OSD + 零碰边） | VR 收起取景（1:1 沉浸光束 + 地格 + T贴） |
|---|---|
| ![VR 举起取景框与 2.39:1 宽银幕遮幅](vr-viewfinder-scope.png) | ![VR 收起取景框无遮挡 1:1 沉浸视角](vr-immersed-skydome.png) |

| VR 暖阳手绘天幕 + 2.39:1 + 快门 44 ms 回显 | Plan B 收起态实拍白模（44.7 ms · 100% 纯净） |
|---|---|
| ![暖阳手绘天幕与 StudioBar 状态显示 44 ms](vr-sun-scope.png) | ![Plan B 离屏白模图无任何辅助线与天幕污染](planb-guide-pure.png) |

---

## 4. 验证数据汇总

- **纯 JVM 单元测试**（`.\gradlew.bat testDebugUnitTest --offline --console=plain`）：**25 / 25 全部通过**（`CameraMotionTest` 7、`FilmSetMathTest` 3、`M2CoreUnitTest` 5、`M4ACoreUnitTest` 7、`SoundSynthTest` 1、`StoryboardExportTest` 2）。
- **MR 布景闭环实测**：`删除选中` 成功移除 `伸探` 并顺延选中 `跪望`，`重置片场` 完整恢复开场 7 件资产及 `伸探` 选态。
- **Plan B 离屏快门延迟与纯净度**（收起取景状态下实测 Shot 27）：
  - `LensStageAudio: Cue=SHUTTER mode=soundpool`
  - `LensStageGuide: png=guide-22297e8b-6037-4b2c-a7ff-0bca20c11a1c.png lens=24 ms=44.720063 bytes=108033`（**< 100 ms**，与收起前完全同源纯净，无辅助光束、无地格、无选中环、无天幕漏光）。
- **稳定性与内存**：同进程（`pid 4542`）完成 MR 删除/重置 → Drop In → 宽银幕/收起切换 → 离屏快拍 → 3 套风格循环 → 返回 MR 沙盘全流程，`FATAL_COUNT = 0`，`dumpsys meminfo com.lensstage.app` 记录 `TOTAL PSS = 248,241 KB`（`Java Heap = 15,740 KB`，`Native Heap = 9,796 KB`）。
