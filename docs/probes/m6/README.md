# Milestone 6 验收报告：PICO OS 6 极简空间 UI/UX、语音输入与原生交互重构

## 1. PICO Spatial SDK 6.3.4 原生交互与触觉反馈

根据 `D:\pico-dev\.pico\6.3\agent-vault\spatial\api-reference\` 与 SDK 字节码核对结果接入以下原生能力：

- **2D 空间悬停**：`com.pico.spatial.ui.foundation.hover.spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = ...)` 挂载至 `Control`、`SpatialSlider` 滑块拇指、设置按钮、运镜录制键与 `CompareSplitView` 分割手柄（`StudioTheme.kt` / `DirectorPanel.kt` / `StoryboardPanel.kt`）。
- **2D 手柄震动反馈**：`com.pico.spatial.ui.foundation.haptic.controllerHapticFeedback(type = hapticType, interactionSource = interactionSource)` 与 `.clickable(...)` 共享同一 `MutableInteractionSource`；快门、步入片场、语音、导出与录运镜触发强触觉反馈 `HandControllerHapticType(200, 420, 28)`，滑块步进通过 `LocalHandControllerHaptic.current` 安全包裹触发 `HandControllerHapticType.Step`（无手柄/模拟器下零异常）。
- **3D MR 沙盘系统级悬停与轻点选中**：
  - `FilmSetRenderer.kt` 为 `!studio` 下全部可交互 `prop-*` 实体挂载 `HoverEffectComponent()`（配合 `createCollisionShapes(false)` 与 `InteractableComponent()`）。
  - `HomeStage.kt` 在独立 `Modifier.pointerInput` 中接入 `detectSpatialTapGesture(..., TargetEntity.any { it.getName().startsWith("prop-") })`，轻点直接调用 `store.select(id)` 并亮起地面选中环，与 `detectSpatialDragGesture` 分链互不冲突。

## 2. 语音导演输入（VoiceInputController + 优雅降级）

- `AndroidManifest.xml` 已声明 `<uses-permission android:name="android.permission.RECORD_AUDIO" />` 与 API 35 包可见性 `<queries><intent><action android:name="android.speech.RecognitionService" /></intent></queries>`。
- `domain/StudioControls.kt` 提供纯 Kotlin `VoiceStateMachine` 与连续滑动条数学映射 `SliderMath`（`-180°..180°` Yaw 归一化、步进吸附与域限幅）。
- `platform/VoiceInput.kt` 封装 `SpeechRecognizer`（`zh-CN`、`EXTRA_PARTIAL_RESULTS = true`）、运行时录音权限请求与 `DisposableEffect` 自动销毁释放；无系统语音服务时直接降级并展示轻量状态胶囊 `"当前设备未启用系统语音识别，请直接输入或真机使用"`，零崩溃保留文本输入。

## 3. 极简减法重构清单

- **MR 左侧 `DirectorDesk`（`740×560 dp`）**：
  - **顶栏精简为 3 项**：左侧「造景台 + 实时道具/灯光计数」，右侧「`⚙ 设置`（绿/灰在线状态点，任意页一键直达 `SettingsPanel`）+ `步入片场 →`」；移除顶栏冗余「分镜墙」按钮。
  - **导航合并为 2 个大触控 Tab（高度 `48 dp`）**：「搭景」与「AI 导演」。
  - **属性卡去按钮化**：移除离散的 `降/升/转-/转+/缩小/放大/压低/抬高/调暗/调亮` 按钮组，替换为连续可捏拖 `SpatialSlider`（人偶/建筑/代码模型：`旋转 -180°..180°`、`缩放 0.30x..2.50x`、`高度 0..2.20 m`；灯光：3 色温胶囊 + `亮度 0..25000 lm` + `俯仰 -80°..0°`）+ 底部极简 XZ 微调垫。
  - **统一「AI 导演」页**：顶部切换 `整场布景` / `代码造物`（选中 `CodeMesh` 时高亮 `对话改模 · <名称>`），核心区为大号 `🎙 语音` 按钮 + 单行输入框 + `执行` 主按钮，下方按模式呈现 3 套视觉风格卡 / 4 个实时编译代码示范与可折叠源码查看器。
- **VR 底部 `StudioBar` & `CameraPad`**：
  - 默认瘦身为单排 6 控件电影操控坞：`[ 24 | 50 | 85 ]`、居中放大红色 `● 快门` 与 `● 录运镜`、`取景框`、`更多 ⌃`、`← 沙盘`。
  - 点击 `更多 ⌃` 平滑展开第二排抽屉（`16:9 / 2.39:1`、4 种轨道预设、`天幕风格`、`复位`与状态胶囊）；底部 `CameraPad` 压薄为 `32 dp` 深空玻璃条（`拖动转向 · 键鼠走位`）。
- **右侧 `StoryboardPanel`**：底栏精简为 4 项（`白模/对比`、`动态片花`、`导出`、`‹ ›`），运动镜头 `首帧/尾帧` 切换收纳至顶部题头。

## 4. 自动化与模拟器实测结果

- **纯 JVM 单元测试**（`.\gradlew.bat testDebugUnitTest --offline --console=plain`）：**40 / 40 PASS**
  - 新增 `M6UiControlsUnitTest`（`5/5`）：`SliderMath` 双向映射、限幅、步进吸附、Yaw 环绕，以及 `VoiceStateMachine` 不可用降级、权限、流式转写与异常恢复状态机。
  - 既有单测全部保持绿灯：`CameraMotionTest`（7）、`FilmSetMathTest`（3）、`M2CoreUnitTest`（5）、`M4ACoreUnitTest`（7）、`M4BCoreUnitTest`（4）、`M5CodeCadUnitTest`（6）、`SoundSynthTest`（1）、`StoryboardExportTest`（2）。
- **`Pico_Emulator_6_3` 实机行为与日志验证**：
  - MR「搭景」页：确认 3 项顶栏、2 大 Tab、连续滑块与底栏 XZ 微调垫完整落在 `560 dp` 窗口内无裁切；切换选择灯光实体（`柔白灯`）正常显示 `4800 lm`、`俯仰 -38°` 连续滑块。
  - MR「AI 导演」页：点击 `🎙 语音` 触发 `LensStageVoice: Speech recognition unavailable on this device; falling back to text input`，页面优雅提示零崩溃；切换 `代码造物` 编译空投 `螺旋旋转楼梯`（`3386 顶点 · 3272 三角面 · 4 批次 · 106.07 ms`）并正常展开/收起源码。
  - VR 1:1 片场与 Plan B 快门：进入 `FilmStudio` 验证单排 6 控件操控坞与 `更多 ⌃` 二排展开动画；触发 `快门` 记录到 `png=guide-3ef1623d-c848-4382-be47-7606282537e7.png lens=24 ms=40.652944 bytes=108033`（**40.65 ms < 100 ms**）；`StoryboardPanel` 点击 `导出` 成功输出 4 个分镜包文件与提示词预览；全程 `FATAL_COUNT = 0`。

## 5. 模拟器实测截图

| MR 极简「搭景」页（滑块属性卡 + 3D 沙盘） | MR「AI 导演」页（🎙 语音 + 优雅降级提示 + 风格卡） |
| --- | --- |
| ![MR 搭景页](mr-stage-tab.png) | ![MR AI 导演页](mr-ai-director.png) |

| VR 单排 6 控件精简操控坞（收起更多） | VR 操控坞（展开 `更多 ⌃` 二排抽屉） |
| --- | --- |
| ![VR 收起态操控坞](vr-dock-compact.png) | ![VR 展开态操控坞](vr-dock-expanded.png) |
