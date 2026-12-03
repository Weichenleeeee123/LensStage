# Milestone 0 · Stage 取景探针

2026-12-03，应用使用 PICO Spatial SDK 6.3.4，测试设备为 Windows 上的 `Pico_Emulator_6_3`（PICO OS 6.3.0）。保留模板的 arm64-v8a 过滤。设备上报支持 arm64-v8a 和 x86_64，原始模板与探针 APK 均成功启动。

## 实时预览

启动应用后保持玩家视角静止。虚拟相机位于玩家右方 6 米，拍摄红色方块和固定青色标尺。方块每两秒切换一次位置。相机的包含列表只有这两个物体，避免取景屏拍到自身。

`SceneCaptureComponent` 以 LOOP 模式、0.1 秒间隔写入 1024 × 576 的 RGBA8_UNORM 目标纹理。取景屏通过 `UnlitMaterial.setBaseColorTextureParameter` 采样同一纹理。日志记录到 `1024x576 target bound=true mode=LOOP`。下列两张模拟器空间截图记录了同一块屏幕的不同内容。

| 方块在左 | 方块在右 |
| --- | --- |
| ![方块在青色标尺左上方](left.png) | ![方块在青色标尺右上方](right.png) |

## 快门路径

核对 6.3.4 编译依赖中的 `TextureResource`、其伴生对象、基类 `Resource`、`SceneCaptureComponent` 和本地官方 API 索引，未找到从该渲染目标读取像素到 CPU 的公开接口。`TextureResource.create(Bitmap)` 的数据方向是从 Bitmap 到纹理。`colorRenderTarget` 返回纹理资源，官方示例 `readBack()` 读取捕获配置及目标有效性。`SurfaceRenderTexture.acquireSurface()` 供媒体生产者写入，与该场景捕获目标类型不同。

据此建议选择 Plan B。预览继续走原生捕获，快门用后台 EGL Pbuffer / GLES 3.0 从同一份几何、相机和灯光状态生成 PNG。后续验收应对照原生预览检查画面方向、遮挡和投影阴影，并测量从触发到拿到完整 1024 × 576 PNG 字节的耗时。本次色块探针仅验证预览和 SDK 接口，尚无离屏出图耗时数据。

## 复验

按项目环境约定设置 Java、Android、PICO、Gradle 和临时目录后，执行：

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
pico-cli emulator start --avd Pico_Emulator_6_3
pico-cli app install app/build/outputs/apk/debug/app-debug.apk --replace
pico-cli app launch com.lensstage.app
```

观察方块是否相对标尺移动。使用 `pico-cli capture screenshot --spatial --size 1024x576 --out <新文件名.png>` 保存评审视角。该命令采集系统合成画面，仅用于复核取景屏。

官方资料位于 Agent Vault 的 `spatial/documentation/spatial-sdk_rendering_render-3d-scenes-or-materials-to-a-texture.md`、`spatial/sample-snippets/sample_scenecapture.md` 和 `spatial/api-reference/com.pico.spatial.core.ecs.resource.md`。二进制签名可用 JDK 的 `javap -public -classpath <core-6.3.4-api.jar> <全限定类名>` 复核。
