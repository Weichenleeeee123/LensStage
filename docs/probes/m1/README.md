# Milestone 1 · 桌边沙盘与沉浸片场

2026-12-03 在 Windows 的 `Pico_Emulator_6_3` 上验证，系统为 PICO OS 6.3.0，APK 使用 Spatial SDK 6.3.4。以下两帧均由 `pico-cli capture screenshot --spatial` 采集。同一块 JSON 阶梯位于伸探人偶左侧，往返后控制窗仍显示所选灯具和 6300 lm 设置。

| MR · Volumetric 沙盘与 Planar 控制窗 | VR · Full Stage |
|---|---|
| ![共享空间中约 0.70 米宽的沙盘及灯光控制窗](shared-table.png) | ![沉浸片场中的阶梯、人偶、拱门及其投影](full-stage.png) |

## 操作与验证

| 路径 | 模拟器结果 |
|---|---|
| 沙盘布景 | 控制器射线直接拖动人偶与灯具，应用收到拖动结束事件，两者的场景坐标均发生改变。控制窗支持沿地面平移、升降、旋转及物体缩放。 |
| 资产与蓝图 | 通过目录补齐全部 15 种 GLB 后，Stage 初始化记录为 15 个实例。单独一轮从初始 7 个实例添加 JSON 阶梯，进入 Stage 时为 8 个。嵌套原语作为一个可调度道具进入状态树。 |
| 灯光 | 选择柔白灯，切换暖琥珀并将光通量从 4800 调到 6300 lm。返回沙盘后复核选中项和数值。三个灯具均使用带实时投影的 SpotLightComponent。 |
| 空间往返 | 点击 Drop In，进入 Full Stage；点击「← 沙盘」，恢复原来的两扇共享空间窗口。两向 SDK Transform 补间的播放控制器均报告完成，时长 0.8 秒。系统启动或恢复容器的时间另计。 |
| 键鼠机位 | W/S 前后、A/D 左右、Q 降/E 升分别收到按键，日志中的对应坐标发生变化。同一方向键长按会持续走位。鼠标拖动底部转向区后，yaw 与 pitch 同时改变。 |
| 运镜预设 | 按 1–4 或点击工具栏可运行推近、横移、升摇、环绕。四条轨迹均有完成记录。复位回到初始机位。 |

## 构建与资产

在项目规定的 D 盘缓存环境下运行 `.\gradlew.bat testDebugUnitTest assembleDebug` 通过。3 个 JVM 测试覆盖跟随机位朝向的移动、预设的起止边界，以及环绕半径和朝向。15 件 GLB 均无骨骼，最大文件为 294832 字节。

`tools/generate_models.py` 使用 NumPy 和 trimesh 重建白模。几何、灯具、相机采用米制坐标。`LensStageStore.state` 供所有容器订阅。原语树的可运行示例位于 `app/src/main/assets/blueprints/steps.json`，打开应用后点击「＋ 阶梯台」即可加载和编辑。
