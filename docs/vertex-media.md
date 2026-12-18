# LensStage 媒体服务设置

在「⚙ 设置」的「生图与生视频服务」可切换「免费体验」、 「Google Vertex AI」、「Vertex 代理」或「火山方舟」。全新安装默认使用内置免费体验网关（支持语音转写、造景、四视图复核与限额剧照生成），可随时在同一处切回自有服务。此设置用于快门生图、录制运镜后的首尾帧生图和「动态片花」。

| 设置 | 填写内容 |
| --- | --- |
| GCP 项目 ID | 已启用 Vertex AI API（`aiplatform.googleapis.com`）并具有模型调用权限的项目 |
| Vertex AI 区域 | 默认 `us-central1`，所填区域须同时提供两个模型 |
| Vertex AI OAuth 访问令牌 | 从有权调用该项目的 Google Cloud 账号获取的短期令牌 |
| Gemini 生图模型 | 默认 `gemini-2.5-flash-image` |
| Veo 生视频模型 | 默认 `veo-3.1-generate-001` |

Google Cloud CLI 已登录时，可在 Windows 用 `gcloud auth print-access-token | Set-Clipboard`，然后把令牌粘贴到设置并保存。应用会记住服务商、项目、区域与模型。从设置页输入的令牌只留在当前进程，退出应用或令牌过期后需要重新填写。凭证走项目级 Vertex AI OAuth，应用无需服务账号私钥。[Google Cloud REST 认证](https://cloud.google.com/docs/authentication/rest)

Gemini 固定接收最多 2 张参考图：含演员机位默认传入「含人偶白模 + 同机位深度遮挡 2D 姿态骨架」（G 组方案），无演员空景自动退化为仅传「白模」（C 组方案）；当指定分镜连续性锚点或自定义人物照时，则以互斥方式替换第 2 张参考图（自定义人物照会先经中性灰边缩框处理，绝不并发超过 2 张输入图）。Veo 支持单首帧和首尾帧，输出 6 秒、720p、16:9 的无声 MP4，无需配置 Cloud Storage。所选服务不可用时，快门仍可查看白模和离线示例，分镜板可播放本地动态预演。[Gemini 生图](https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/capabilities/image-generation) · [Veo 3.1](https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/veo/3-1-generate)

## 本机 Debug 构建使用 .env

在仓库根目录的 `.env` 添加以下配置。已有 `.env` 可直接追加，字段也列在 `.env.example`。

```dotenv
MEDIA_PROVIDER=VERTEX
VERTEX_PROJECT_ID=your-gcp-project-id
VERTEX_REGION=us-central1
VERTEX_IMAGE_MODEL=gemini-2.5-flash-image
VERTEX_VIDEO_MODEL=veo-3.1-generate-001
VERTEX_ACCESS_TOKEN=
```

把短期 OAuth 令牌填入 `VERTEX_ACCESS_TOKEN`，重新构建并安装 Debug APK。也可以留空令牌，每次运行从设置页填写。启动时，非空的 `.env` 字段优先于应用保存的值，空字段沿用已保存设置或默认值。应用内切换会立即生效，下次启动会再次应用 `.env` 的非空字段。

`.env` 已被 Git 忽略。填写令牌后，生成的 Debug APK 会包含该短期凭证，请只在本机使用。Release 构建不会注入这些配置。


## 长期使用

在「⚙ 设置」选择「Vertex 代理」，填写 Cloud Run HTTPS 地址和代理凭证。凭证由 Android Keystore 加密保存，Google 访问令牌在服务端自动更新。[Cloud Run 部署和验收](../deploy/vertex-proxy/README.md)

本地 Debug 构建也可以从 `.env` 预填代理地址和凭证。

```dotenv
MEDIA_PROVIDER=VERTEX_PROXY
VERTEX_PROXY_URL=https://your-service.run.app
VERTEX_PROXY_ACCESS_TOKEN=
```

将 Secret Manager 中 `lensstage-proxy-key` 的值填入 `VERTEX_PROXY_ACCESS_TOKEN`，启动模拟器后，在仓库根目录运行 `.\gradlew.bat -PembedLocalDebugKeys=true installDebug`，然后重新打开应用。Gradle 会读取主机上的 `.env` 并把新配置装进 Debug APK。每次修改 `.env` 后执行同一条命令即可同步。该值只会用于同一份 `.env` 中的有效 HTTPS 代理地址。留空可继续使用应用设置里保存的凭证。填入凭证的 Debug APK 仅供本机使用，Release 构建不会注入这些值。
