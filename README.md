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

1. **黑白极简导演台与干净冷启动（M10 + Monochrome Minimalist）**
   - 借鉴 Leica / ARRI 监视器的曜石黑磨砂玻璃、纯白硬朗边框与仅留给快门/录制的电影红（`#E53935`），让界面退居幕后、把色彩还给 3D 片场。
   - 冷启动仅保留带有程序化质感地板的干净 `14m × 12m` 空台与一盏棚顶补光；左侧默认呈现「AI 造景」双页（语音/文字输入 + 3 张实绘灵感卡片 + 折叠的「进阶选项」），右侧分镜墙仅在拍下本轮第一张实景镜头后自然展开。
2. **两阶段 AI 全景造景 + 沙盒 Code-to-Mesh + 分层建造动画（M7 / M8）**
   - **Stage 1（空间骨架规划）**：AI 规划 `14m × 12m` 空间骨架（`courtyard` 庭院 / `street` 街巷 / `terrace` 露台 / `interior` 室内 / `plaza` 柱廊）、演员走位、灯光布局与推荐机位，并自动运行视线遮挡检查（`ensureClearCameraSightline`）。
   - **Stage 2（沙盒 Code-to-Mesh）**：建筑主体在沙盒 Kotlin `CodeCadEngine` 中编译生成，支持 `grounded` / `stack` / `floating` 锚点规则与 7 种复合建筑图元，通过 3D AABB 连通性校验（`MeshIntegrityValidator`）与最多 2 轮 LLM 自修复，杜绝漂浮碎片。
   - **ECS 帧时钟建造动画**：骨架、主体建筑、前景道具与灯光按高度分层、以自身底面为锚点自下而上（约 `1.2s–1.8s`）错峰升起，支持拖拽/拍摄随时稳态打断。
3. **1.05 秒无黑场 MR ↔ VR 透视潜入（M9.5）**
   - 依托 `StageStyle.Mixed` 原生视频透视、透明混合（`BlendingMode.TRANSPARENT`）的 360° 全景天空球，以及 ECS 世界坐标跨容器交接。
   - 点击「步入片场」后，桌面沙盘以当前真实桌面位姿为锚点按 `withFrameNanos` 指数放大到 1:1（约 `1.05s`），真实房间透视随着天幕透明度平滑溶解，末端再淡出取景监视器；回程先收起监视器，再沿同一曲线缩回桌面，全程零黑屏切场。
4. **物理级取景器、1.00 px Plan B 白模与 AI 分镜输出（M1–M4 / M9）**
   - 悬浮电影监视器支持 `24 mm / 50 mm / 85 mm` 定焦切换与 `16:9 / 2.39:1 SCOPE` 变形宽银幕画幅遮罩。
   - **Plan B 光学对齐管线**：离线 OpenGL ES 3.0 Pbuffer（`1024×576`）在 24/50/85 mm 下与原生监视器轮廓距离中位数均为 **1.00 px**（约 `45–96 ms`），为下游生图/生视频提供精准构图底图。
   - 支持 **6DoF 10Hz 运镜轨迹录制与翻译**、**一句话增量改景**（本地即时响应 + 联机 `scene_patch`）、**VR/MR 直接抓握拖拽与双指缩放旋转**，以及分镜墙的 **白模 ↔ 剧照对拉滑块**、**5 秒视频内嵌播放** 和 **6 文件制片包导出**（可直接对接即梦 / 可灵等创作流）。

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

所有功能均在 Windows 11 桌面端 `Pico_Emulator_6_3`（PICO OS 6.3.0 / PICO Spatial SDK 6.3.4 / OpenGL ES 3.2 via ANGLE-Vulkan）完成实测，完整报告与原始截图/录屏留档于 `docs/probes/`：

- **M8 两阶段导演与空间建造**：[验收报告](docs/probes/m8/README.md)（含真实 DeepSeek API 整景生成实录与自下而上建造抽帧）
- **M9 片场 PBR 材质与增量改景**：[验收报告](docs/probes/m9/README.md)（3 套 512×512 程序化地面贴图 + 360° 全景天空 + 24/50/85 mm 1.00 px 对齐基线）
- **M9.5 MR↔VR 双向透视入景**：[验收报告](docs/probes/m95/README.md) · [双向实录 MP4](docs/probes/m95/courtyard-roundtrip.mp4)（入场 1.066s / 回程 1.083s，无切黑与终点跳正）
- **M10 空台冷启动与两页导演台**：[验收报告](docs/probes/m10/README.md)（83/83 JVM 单测 + 12/12 AndroidJUnitRunner 模拟器集成测试 + Vertex AI Gemini 实拍首张分镜）

| 测试与对齐项目 | 实测结果 |
| --- | --- |
| JVM 单元测试（`testDebugUnitTest`） | **83 / 83** 通过（零失败、零跳过） |
| 模拟器真机集成测试（`connectedDebugAndroidTest`） | **12 / 12** 通过（含 EGL/GLES Pbuffer 白模真机落盘测试） |
| Plan B 白模轮廓对齐中位数（24 / 50 / 85 mm） | **1.00 px / 1.00 px / 1.00 px** |
| Plan B 单帧离屏渲染耗时 | **~48.7–96.1 ms**（`1024×576` RGBA PNG） |

---

## 评委体验指南（免 API Key 即可完整运行）

本应用在未配置任何在线大模型 / 生图 / 生视频 Key 时，**所有核心空间能力均可零网络离线完整体验**：

1. **冷启动 & 一键布景**：首次启动进入 MR 桌面空台。在「AI 造景」选一张灵感片场卡片即可搭景；「定制道具 → 螺旋楼梯 / 月洞门」可体验 Code-to-Mesh 编译。如需查看或编辑源码，先在「设置」启用「开发者源码编辑」。
2. **微调与增量改景**：「布景微调」可增删道具、调灯；有布景时，AI 默认「微调当前片场」，输入 `把灯调暗` 等指令可增量修改。整场替换需选择「新建片场」或确认「新建并替换」；「↶ / ↷」支持 20 步撤销与重做。
3. **1.05s 透视入景与拍分镜**：点击沙盘下方或导演台右上角的「步入片场」，沙盘将在约 1.05 秒内无缝放大为 1:1 实景片场；切换 `24 / 50 / 85 mm` 焦段与 `16:9 / 2.39:1` 画幅并点击红色快门按钮，即刻在当前真实机位渲染 `1024×576` Plan B 光学对齐白模并自动弹出右侧分镜墙，支持对拉预览、录制 6DoF 运镜轨迹与本地制片包导出。
4. **场次与定妆**：在「场次」保存、加载和切换布景，恢复「历史分镜」，或选一张已生成的剧照作为连续性锚点。「移除」只从场次列表隐藏，不删除文件。在「定妆与风格参考」上传定妆照或切换内置定妆卡，风格词输入后点「应用」。
5. **在线能力（可选）**：「设置」可录入 **DeepSeek** 与 **火山方舟 Ark / Google Vertex AI** 凭证，凭证使用 Android Keystore 加密后保存在本机。在线生成会同时发送构图白模、定妆照和（如有）连续性参考；运镜尾帧以已生成的首帧为参考。

---

## 技术栈与本地构建

- **SDK 与环境**：Kotlin + Jetpack Compose for Spatial · PICO Spatial SDK `6.3.4` · Android SDK `35`（`minSdk 35`, `arm64-v8a`）
- **核心模块**：
  - `app/src/main/java/com/lensstage/app/spatial/` — ECS 空间舞台、MR↔VR 过渡时间轴、透明天幕与程序化 PBR 材质、VR/MR 空间直操
  - `app/src/main/java/com/lensstage/app/director/` — 两阶段导演规划、五套参数化空间骨架、视线防遮挡、增量 Patch 与 Code-to-Mesh 引擎
  - `app/src/main/java/com/lensstage/app/gl/` — OpenGL ES 3.0 Pbuffer Plan B 离屏光学对齐渲染管线
  - `app/src/main/java/com/lensstage/app/network/` — DeepSeek / Volcengine Ark / Google Vertex AI & Proxy 多后端适配与离线回退
  - `app/src/main/java/com/lensstage/app/ui/` — 黑白极简双页导演台、电影取景监视器与分镜墙

### 本地构建与测试

```bash
# 如需在 debug 包预置本地调试 Key，可先复制环境变量模板（.env 已被 .gitignore 忽略）
cp .env.example .env

# 运行全部 JVM 单测并构建 Debug / Release APK
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

---

## 团队信息

- **创作团队**：李伟宸（Weichen Li）、李子睿
- **联系邮箱**：weichenleeeee@outlook.com
- **赛事声明**：本项目为 **PICO Space Program 2026** 参赛原创作品，欢迎通过 GitHub Issue 或邮件交流指正。
