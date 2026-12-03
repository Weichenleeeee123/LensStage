# M3 · 6DoF 运镜录制、分镜包导出、VR 360° 天幕与视觉打磨

2026-12-03 在 Windows 的 `Pico_Emulator_6_3`（PICO OS 6.3.0 `x86_64`，Spatial SDK 6.3.4，主机 GPU RTX 4070 Laptop，ANGLE / Vulkan 后端）上完成 Milestone 3 全流程实测与验收。工程已同步完成 M2 尾项修复、`testDebugUnitTest` 18 项纯 JVM 单测与 `assembleDebug` 构建。

---

## 1. M2 验收尾项修复清单（Commit `55dacb7`）

- **快门按钮排版修复**（`DirectorPanel.kt`）：`StudioBar` 红色快门按钮从 `"● 快门"` 纯文本改为 `Row` + `CircleShape` `Box(10.dp)` + `Spacer(8.dp)` + `Text("快门")`，实测消除圆点与文字重叠。
- **在线联调超时放宽与解析加固**：
  - `SceneBlueprintClient` 超时调整为 `8000 ms`，解析前剥离可选 ```` ```json ... ``` ```` 代码块，并对单个非法 `asset` / 越界属性做跳过容错。
  - `ArkTransport` `readTimeout` 与 `ImageGeneratorClient` 超时统一放宽至 `25000 ms`，`LensStageStore.config` 补充 `@Volatile`。
- **原子化镜头编号与文件命名规范**：`FilmProduction.allocateShotNumber` 使用 `AtomicInteger` 保证并发快拍编号单调递增不冲突；`CaptureProbe.kt` 重命名为 `Viewfinder.kt`。
- **纯 JVM 单元测试**：新增 `M2CoreUnitTest` 覆盖 `verticalFov`（24/50/85 mm）、`filmPrompt`（左右主光/仰俯平视/无灯兜底）、`ProceduralBlueprint.decode`、代码块剥离与容错解析、以及多线程并发编号分配。

---

## 2. 6DoF 运镜录制与运动学转译实测

- **交互与采样**：`StudioBar` 新增「录制运镜」按钮，支持点击录制（3.0 秒自动停止或再次点击提前结束）与按住松手结束，可配合 `WASD + Q/E`、鼠标转向及 4 种一键轨道预设（推近 / 横移 / 升摇 / 环绕）同步录制。`MotionRecorder` 按 10 Hz 采样相机位姿并在起止点自动触发 Plan B 快门抓拍与闪白反馈。
- **运动学转译**：`MotionTranslator`（纯 Kotlin `domain/CameraMotion.kt`）在相机局部坐标系分解位移与偏航/俯仰增量，识别 13 种运镜动作（含 `ORBIT_LEFT` / `ORBIT_RIGHT` 复合判定与 180° 偏航角跨越处理）及强度等级（`SUBTLE` / `MODERATE` / `DYNAMIC`），自动生成即梦 / 可灵可用的中英文运镜分镜提示词。
- **模拟器实测（Shot 23 · 环绕 `ORBIT`）**：
  - 日志记录：`Recorded shot=23 samples=23 primary=ORBIT_RIGHT secondary=null intensity=DYNAMIC startMs=67 endMs=48`
  - 起止位姿：`(0.00, 1.43, 4.20) m, yaw=0.0°` → `(2.23, 1.43, 3.56) m, yaw=32.0°`（`localRightMeters=2.345 m`，`deltaYawDegrees=32°`）
  - 提示词预览界面：

![Shot 23 运镜录制后在分镜墙打开提示词预览与复制面板](motion-storyboard.png)

---

## 3. 即梦 / 可灵分镜包一键导出与 `adb pull` 核验

在右侧故事板分镜墙点击 **导出分镜包**，`StoryboardExporter` 将当前镜头或运镜片段写入应用外部可拉取目录 `getExternalFilesDir("exports/<pack-id>")`。

![Shot 23 一键导出分镜包后界面展示导出文件数与外部路径](motion-export.png)

通过 `adb shell ls -la /sdcard/Android/data/com.lensstage.app/files/exports/shot23_e37f9f_20261203_195958` 及 `adb pull` 实测拉取（6 个文件共 376,994 字节，0 skipped）：

| 文件名 | 大小（字节） | 内容与核验结论 |
|---|---:|---|
| `first_frame_guide.png` | 108,033 | 首帧 1024×576 Plan B 白模图，纯黑背景、聚光灯阴影清晰，与 VR 天幕完全隔离 |
| `last_frame_guide.png` | 115,575 | 尾帧 1024×576 Plan B 白模图（`yaw=32°` 环绕构图），透视与阴影对齐 |
| `first_frame_still.jpg` | 91,118 | 首帧风格剧照 |
| `last_frame_still.jpg` | 54,717 | 尾帧风格剧照 |
| `camera_motion.json` | 5,650 | 含 `focalMm=24`、`verticalFovDeg=45.75`、3 盏灯光参数、`kinematics` 与 23 帧 10Hz 轨迹 |
| `jimeng_kling_prompt.txt` | 1,901 | 可直接粘贴至即梦 / 可灵的中英文运镜分镜提示词与机位参数 |

导出的 `jimeng_kling_prompt.txt` 实测节选：

```text
# LensStage 分镜包 / Jimeng & Kling Storyboard Pack
镜头编号: Shot 23
风格定妆: 雨夜侦探 (RAIN)
焦段参数: 24 mm (vFOV 45.75°)
运镜解析: 右环绕 · 大幅流畅 (Dynamic sweeping Orbit Right) | 3.0s | 23 samples @ 10Hz

=== 即梦 / 可灵 中文运镜分镜提示词 ===
【雨夜侦探 · 24mm 电影镜头 · 平视机位】雨夜巷口，侦探穿过拱门，街灯下有人跪地等候。 镜头在3.0秒内以大幅流畅的节奏向右弧形环绕，平滑过渡至尾帧构图，严格保持主体身份、服装与空间透视连续一致。暖琥珀主光位于画面左侧，电影级质感，无字幕无水印。
```

---

## 4. VR 360° 氛围天幕、空间音效与毛玻璃打磨

- **360° 氛围天幕与 Plan B 隔离**：通过 `tools/generate_skydomes.py` 生成 3 张 1024×512 等距柱状投影柔和天幕（`app/src/main/assets/sky/{rain,neon,sun}.jpg`），切入 Full Space `Stage` 时随 0.8 秒跃迁渐显；天幕挂载于 `viewYaw` 下，未加入 `Viewfinder` 的 `INCLUDE_RENDER_LIST_ONLY` 渲染列表，也未进入 `GuideRenderer`（Plan B）管线。
- **本地合成音效与快门闪白**：`SoundSynth` 纯代码合成 22050 Hz 16-bit PCM WAV（快门 `SHUTTER`、跃迁 `DROP_IN`、录制起止 `REC_START` / `REC_STOP`）；实测中 `DROP_IN` 走 PICO Spatial `ObjectAudioComponent` (`mode=spatial`)，`SHUTTER` / `REC_START` / `REC_STOP` 由 `StudioAudio` 回落 `SoundPool` (`mode=soundpool`)，取景框实体同步触发 140 ms 闪白反馈与工具栏白边高亮。
- **Planar 毛玻璃层次与无遮挡排布**：`DirectorDesk` 与 3 扇 `StoryboardPanel` 启用 `enableMaterialBackground = true` 并配合统一 `StudioTheme` 半透明梯度与描边卡片，MR 沙盘与 VR 片场均无文字裁剪、按钮重叠或面板溢出。

| MR 沙盘毛玻璃界面 | VR · 雨夜侦探天幕 |
|---|---|
| ![MR Shared Space 毛玻璃布景面板、微缩沙盘与分镜墙](mr-glass.png) | ![VR Full Stage 雨夜侦探 360° 天幕与 StudioBar 排版](sky-rain.png) |

| VR · 暖霓虹天幕 | VR · 暖阳手绘天幕 |
|---|---|
| ![VR Full Stage 暖霓虹 360° 天幕](sky-neon.png) | ![VR Full Stage 暖阳手绘 360° 天幕](sky-sun.png) |

---

## 5. JVM 单测与连续操作稳定性验证

- **纯 JVM 单元测试**（`.\gradlew.bat testDebugUnitTest --offline`）：**18 / 18 全部通过**（`CameraMotionTest` 7、`M2CoreUnitTest` 5、`FilmSetMathTest` 3、`StoryboardExportTest` 2、`SoundSynthTest` 1）。
- **连续多轮操作与内存状态**：同一应用进程（`pid 3036`）连续完成 3 轮 3 秒运镜录制（Shot 21–23）、导出分镜包、50/85/24 mm 连续快拍（Shot 24–26）以及 MR ↔ VR 0.8 秒空间往返后进程稳定存活，`logcat` 零 `FATAL EXCEPTION` / `ANR` / `OutOfMemoryError`。
  - `adb shell dumpsys meminfo com.lensstage.app`：`TOTAL PSS = 241,672 KB`（`Java Heap = 11,100 KB`，`Native Heap = 10,416 KB`，`Bitmap (nonmalloced) = 4 / 4,314 KB`）。
  - 注：以上运行态与内存数据均采集自 Windows `Pico_Emulator_6_3` 离线示例环境，真机声场表现与在线生图服务延迟需结合实机与有效凭证环境另行实测。
