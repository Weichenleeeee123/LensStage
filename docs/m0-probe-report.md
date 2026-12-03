# Milestone 0 技术探针验证报告（PICO Spatial SDK 6.3.4 + PICO OS 6.3.0 模拟器）

> **验证日期**：2026-12-03  
> **目标设备**：`Pico_Emulator_6_3`（`emulator-5554`，PICO OS 6.3.0 `x86_64`）  
> **工程版本**：`com.lensstage.app`（Kotlin + Jetpack Compose + PICO Spatial SDK `6.3.4`，`stage` 模板）

---

## 1. 核心探针结论汇总

| 验证项 | 实测结果 | 工程决策与注意事项 |
|---|---|---|
| 模拟器启动与安装 | ✅ 成功 | `Pico_Emulator_6_3` 正常启动，默认 `arm64-v8a` APK 可在模拟器直接安装与运行，零闪退 |
| `TextureResource.isRenderTexturePixelFormatSupported` | ✅ 全支持 | 实测日志：`RGBA8_UNORM=true, RGBA8_SRGB=true, DEPTH24_STENCIL8=true` |
| `SceneCaptureComponent` 实时取景 | ✅ 成功出图 | `colorTargetBound=true, depthTargetBound=true, valid=true`；见附图 [m0-spatial-probe.png](./m0-spatial-probe.png)，右侧浮窗实时渲染虚拟相机侧拍透视、聚光灯锥与实时阴影 |
| `RenderTexture` GPU→CPU 回读 | ❌ SDK 未暴露 | 检索官方 `6.3.4` API 参考（`com.pico.spatial.core.ecs.resource.md`），`TextureResource` 无 `readPixels` / `toBitmap` 接口 |
| **取景与快门方案定案** | **✅ Plan B 定案** | **实时取景框**：原生 `SceneCaptureComponent` + `RenderTexture` + `UnlitMaterial`<br>**快门出图 PNG**：后台轻量离屏 OpenGL ES 3.0 (EGL Pbuffer) 渲染同一份 `LensStageStore` 坐标/灯光/FOV（M2 实现） |
| 实时灯光与阴影 | ✅ 正常 | `SpotLightComponent(castsShadowEnabled = true)` + `DynamicShadowComponent` 在地面投出清晰动态阴影 |
| 程序化 3D 原语建模 | ✅ 原生支持 | `MeshResource` 提供 `createBox / createCapsule / createSphere / createCylinder / createCone / createPlane / createTorus / createWithRawMesh`，可直接支撑 LLM 代码化 3D 建模（Procedural Blueprint DSL） |

---

## 2. 实测关键坑点与编码规范（Milestone 1–3 必读）

2026-12-03 已确认采用 Plan B。Milestone 2 须在同一布景、灯光和相机位姿下对照原生预览验证构图、遮挡和投影阴影，并实测从快门触发到取得完整 1024×576 PNG 字节的耗时小于 100 ms。计时包含离屏绘制、像素回读与 PNG 编码。

1. **绑定 `RenderTexture` 顺序铁律**
   - **必须**先调用 `content.addEntity(captureEntity)` 把相机实体加入容器，**之后**再调用 `captureComponent.setColorRenderTarget(colorTarget)` 和 `setDepthRenderTarget(depthTarget)`，否则绑定返回 `false`。
2. **全局资源生命周期**
   - 对跨帧/异步使用的 `TextureResource`、`MeshResource`、`Material` 调用 `.toGlobal()`，并在 `DisposableEffect.onDispose` 中**先 `entity.destroy()`、再 `resource.close()`**。
3. **材质绑定纹理写法**
   - `UnlitMaterial.create()` 需配合 `setBaseColor(Color4.WHITE)` 和 `setBaseColorTextureParameter(MaterialTextureParameter(colorTexture))`。
4. **Emulator 默认视点高度**
   - 实测 `DefaultStage` 默认相机眼高约为 **`y ≈ 1.4m`**（站立人眼高度），桌边微缩沙盘建议摆在 `y ≈ 0.85m–1.15m, z ≈ -1.2m`；沉浸 1:1 片场地面建议在 `y ≈ 0.0m`（或随玩家身高微调）。
5. **本地磁盘与环境变量约束**
   - 任何命令必须保持 `JAVA_HOME`、`PICO_HOME`、`ANDROID_HOME`、`ANDROID_SDK_ROOT`、`GRADLE_USER_HOME`、`TEMP/TMP` 指向 `D:\pico-dev`（已通过 NTFS Junction 保护 C 盘）。

---

## 3. 实测运行时日志与截图证据

```text
12-03 13:05:39.697  7206  7206 I LensStageM0: RenderTexture support -> RGBA8_UNORM=true, RGBA8_SRGB=true, DEPTH24_STENCIL8=true
12-03 13:05:39.751  7206  7206 I LensStageM0: SceneCapture initialized: format=RGBA8_UNORM, colorTargetBound=true, depthTargetBound=true, valid=true
```

- 实机截图（Spatial 层 1920×1080）：`docs/m0-spatial-probe.png`（左前为白模片场与聚光灯实时阴影，右前为 `SceneCaptureComponent` 实时渲染的 16:9 侧拍监视器）。
