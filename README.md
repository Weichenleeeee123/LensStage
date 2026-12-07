# 造景台 / LensStage

> **PICO Space Program 2026 · PICO Spatial 赛道参赛作品**
>
> 面向 PICO OS 6 的 **零建模 AI 空间导演预演片场（AI Spatial Pre-Vis Studio）** —— 从真实桌面上的 MR 微缩沙盘开始，一句话建造可交互的 `14m × 12m` 完整片场，并在 **1.05 秒**内透视潜入 1:1 实景机位拍出可直接对接后期的电影分镜。

![造景台 LensStage](vibelab-assets/landscape.jpg)

![造景台 MR 冷启动与黑白极简导演台](vibelab-assets/detail-1.jpg)

---

## 为什么只能在 XR 里成立（Only in XR）

传统 2D 分镜工具只能在平面格子里「画框」，无法回答导演真正关心的三个空间问题：**机位站在哪里、广角/长焦压迫感有多强、主角走位是否被建筑立柱遮挡**。

《造景台》围绕 PICO OS 6 的 `Stage` 混合现实空间从第一性原理重构了「造景 → 走位 → 拍摄」链路：

1. **黑白极简导演台与干净冷启动**
   - 借鉴 Leica / ARRI 监视器的曜石黑磨砂玻璃、纯白硬朗边框与仅留给快门/录制的电影红（`#E53935`），让界面退居幕后、把色彩还给 3D 片场。
   - 主操作、次级操作、幽灵按钮和危险操作使用四级样式。首次进入 MR 时，空台、语音与文字输入、三张灵感卡片及折叠的「定妆/画风」在首屏可见。定妆照与自定义画风可随草稿自动保存。
2. **两阶段 AI 全景造景 + 沙盒 Code-to-Mesh + 分层建造动画（M7 / M8）**
   - **Stage 1（空间骨架规划）**：AI 规划 `14m × 12m` 空间骨架（`courtyard` 庭院 / `street` 街巷 / `terrace` 露台 / `interior` 室内 / `plaza` 柱廊）、演员走位、灯光布局与推荐机位，并自动运行视线遮挡检查（`ensureClearCameraSightline`）。
   - **Stage 2（沙盒 Code-to-Mesh）**：建筑主体在沙盒 Kotlin `CodeCadEngine` 中编译生成，支持 `grounded` / `stack` / `floating` 锚点规则与 7 种复合建筑图元，通过 3D AABB 连通性校验（`MeshIntegrityValidator`）与最多 2 轮 LLM 自修复，杜绝漂浮碎片。
   - **ECS 帧时钟建造动画**：骨架、主体建筑、前景道具与灯光按高度分层、以自身底面为锚点自下而上（约 `1.2s–1.8s`）错峰升起，支持拖拽/拍摄随时稳态打断。
3. **1.05 秒无黑场 MR ↔ VR 透视潜入（M9.5）**
   - 依托 `StageStyle.Mixed` 原生视频透视、透明混合（`BlendingMode.TRANSPARENT`）的 360° 全景天空球，以及 ECS 世界坐标跨容器交接。
   - 点击「步入片场」后，桌面沙盘以当前真实桌面位姿为锚点按 `withFrameNanos` 指数放大到 1:1（约 `1.05s`），真实房间透视随着天幕透明度平滑溶解，末端再淡出取景监视器；回程先收起监视器，再沿同一曲线缩回桌面，全程零黑屏切场。
4. **MR 沙盘调度与 VR 实景取景**
   - 在 MR 拖动 `cam-mini` 相机，打开实时取景小窗，或从半透明镜头针回到旧机位。180° 动作轴提示协助检查越轴，演员可原地切换八种姿态并命名。灯具支持预设、瞄准、亮度、色温、俯仰、朝向、高度和柔／标／硬三种光束。
   - 在 VR 使用头显和控制器 6DoF 跟踪及摇杆移动，使用「🎙 调度」、所选道具的 HUD 和「↶」撤销就地调整。监视器支持 `24 / 35 / 50 / 85 mm`、荷兰式倾斜和 `16:9 / 2.39:1`。可录制 3 秒或 5 秒的 10 Hz 运镜，或用 A→B 关键帧编排镜头。
   - **Plan B 光学对齐管线**：离线 OpenGL ES 3.0 Pbuffer（`1024×576`）在 24/50/85 mm 下与原生监视器轮廓距离中位数均为 **1.00 px**（约 `45–96 ms`），为下游生图/生视频提供精准构图底图。
5. **单窗口分镜台与交付**
   - 在胶片条中调整镜头顺序、设定连续性基准、对拉白模和 AI 剧照、填写单镜表演词并生成动态分镜。视频生成可取消，成片在 VR 中通过 `TextureView` 播放，整组镜头可用「▶ 预演」查看粗剪。
   - 单镜与整场 ZIP 从同一入口导出，可用同一局域网内的设备扫码取包。宽银幕剧照与白模以原生 `2.39:1` 左右的像素尺寸交付。重新打开已保存场次会恢复该场的分镜，未保存的工作会自动从草稿恢复。在线凭证使用 Android Keystore 加密保存在本机。

---

## 视觉展示与核心流程

| 雨夜东方古亭庭院（1:1 实景取景） | 赛博霓虹纵深长街 | 落日山城阶梯咖啡馆 |
| :---: | :---: | :---: |
| ![雨夜庭院](vibelab-assets/detail-6.jpg) | ![赛博长街](vibelab-assets/detail-3.jpg) | ![暖阳山城](vibelab-assets/detail-4.jpg) |

| MR → VR 1.05s 无黑场透视潜入实录 | Plan B 双端 1.00 px 光学对齐（24/50/85 mm） |
| :---: | :---: |
| ![MR 到 VR 透视入景](vibelab-assets/detail-2.jpg) | ![Plan B 光学对齐](vibelab-assets/detail-5.jpg) |

---

## 里程碑验收与实测指标

Waves 1–6 使用 Windows 上的 PICO Emulator 6.3（PICO OS 6.3.0，PICO Spatial SDK 6.3.4）验证。早期里程碑报告和截图保存在 `docs/probes/`。

- **M8 两阶段导演与空间建造**：[验收报告](docs/probes/m8/README.md)（含真实 DeepSeek API 整景生成实录与自下而上建造抽帧）
- **M9 片场 PBR 材质与增量改景**：[验收报告](docs/probes/m9/README.md)（3 套 512×512 程序化地面贴图 + 360° 全景天空 + 24/50/85 mm 1.00 px 对齐基线）
- **M9.5 MR↔VR 双向透视入景**：[验收报告](docs/probes/m95/README.md) · [双向实录 MP4](docs/probes/m95/courtyard-roundtrip.mp4)（入场 1.066s / 回程 1.083s，无切黑与终点跳正）
- **M10 空台冷启动与两页导演台**：[验收报告](docs/probes/m10/README.md)（83/83 JVM 单测 + 12/12 AndroidJUnitRunner 模拟器集成测试 + Vertex AI Gemini 实拍首张分镜）

| 测试与对齐项目 | 实测结果 |
| --- | --- |
| Wave 6 JVM 单元测试（`testDebugUnitTest`） | **145 / 145** 通过，0 失败、0 错误、0 跳过 |
| Wave 6 构建 | Debug APK、Release APK 和 `compileDebugAndroidTestKotlin` 通过 |
| Wave 6 PICO Emulator 6.3.0 仪器测试（`AndroidJUnitRunner`） | **14 / 14** 通过，含 EGL/GLES Pbuffer 白模落盘测试 |
| Plan B 白模轮廓对齐中位数（24 / 50 / 85 mm） | **1.00 px / 1.00 px / 1.00 px** |
| Plan B 单帧离屏渲染耗时 | **~48.7–96.1 ms**（`1024×576` RGBA PNG） |

Wave 6 在 PICO Emulator 6.3.0 上实测 DeepSeek 联机布景，使用 35 mm 和 2.39:1 拍摄两张 Vertex AI Gemini 剧照，第二张引用第一张作为连续性基准。Veo 按单镜表演词生成 `1280×720`、6 秒 MP4，在 VR 分镜台内播放，第二镜任务可单独取消。整场 ZIP 内两镜的白模均为 `1024×428`，剧照均为 `1344×562`。强制停止应用后恢复了未手动保存的灯光修改，加载场次时恢复了该场两张分镜。

短运镜可向 Veo 请求 4 秒输出。本次联机使用的已部署代理沿用 6 秒设置，4 秒参数已通过仓库内代理测试。

---

## 评委体验指南（免 API Key 即可完整运行）

本应用在未配置任何在线大模型 / 生图 / 生视频 Key 时，**所有核心空间能力均可零网络离线完整体验**：

1. 在 MR 左侧「AI 造景」直接点一张灵感片场卡片。展开「定妆/画风 ▾」可换内置定妆、上传参考照或输入画风即可自动生效。
2. 在「布景微调」选择演员换姿、命名或移动，选择灯具可调五项参数、设光束和瞄准目标。打开「取景小窗」检查构图，或输入 `把灯调暗` 微调当前片场。
3. 点「步入片场 →」进入 1:1 VR 片场。选 `35 mm` 和 `2.39`，点「拍剧照」。展开「工具 ▾」可设置荷兰式倾斜、录制 3 秒／5 秒采样，或分两次记录 A→B。
4. 在分镜台的胶片条选镜头，切换「对比」，然后用「⋯」设基准、填表演词或调顺序。在「视频」中生成与取消任务，用「▶ 预演」看粗剪，从「↗ 导出」选择单镜或整场 ZIP，或扫码取包。
5. 回到 MR，打开顶部的「场次」菜单（已有布景时显示场名和道具数），可保存或加载场次。已归档镜头仍可从「历史分镜」查看。退出后重新打开会自动恢复当前草稿。
6. 联机演示可在「设置」配置 DeepSeek 和火山方舟 Ark 或 Google Vertex AI。剧照生成使用构图白模、定妆照与可选的连续性基准，运镜尾帧可沿用已生成的首帧作为参考。

---

## 技术栈与本地构建

- **SDK 与环境**：Kotlin + Jetpack Compose for Spatial · PICO Spatial SDK `6.3.4` · Android SDK `35`（`minSdk 35`, `arm64-v8a`）
- **核心模块**：
  - [`domain/`](app/src/main/java/com/lensstage/app/domain/) — 布景数据、沙盒 Code-to-Mesh、光学、动作轴与运镜
  - [`state/`](app/src/main/java/com/lensstage/app/state/) — 场次与草稿、撤销与重做、分镜制作和 ZIP 导出
  - [`ai/`](app/src/main/java/com/lensstage/app/ai/) — DeepSeek 导演规划、增量改景、Ark、Vertex AI 与离线回退
  - [`render/`](app/src/main/java/com/lensstage/app/render/) — 镜头构图与离屏 OpenGL ES 白模渲染
  - [`platform/`](app/src/main/java/com/lensstage/app/platform/) — PICO 空间应用生命周期与输入
  - [`content/`](app/src/main/java/com/lensstage/app/content/) — ECS 舞台、MR↔VR 过渡与空间交互
  - [`ui/`](app/src/main/java/com/lensstage/app/ui/) — Compose 导演台、VR 控制与分镜工作台

### 本地构建与测试

```bash
# 如需在 debug 包预置本地调试 Key，可先复制环境变量模板（.env 已被 .gitignore 忽略）
cp .env.example .env

# 运行 JVM 单测、构建两个 APK 并编译 Android 仪器测试
./gradlew testDebugUnitTest assembleDebug assembleRelease compileDebugAndroidTestKotlin
```

---

## 团队信息

- **创作团队**：李伟宸（Weichen Li）、李子睿
- **联系邮箱**：weichenleeeee@outlook.com
- **赛事声明**：本项目为 **PICO Space Program 2026** 参赛原创作品，欢迎通过 GitHub Issue 或邮件交流指正。
