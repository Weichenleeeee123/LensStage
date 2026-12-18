# LensStage Vertex AI & 免费体验后端网关

Cloud Run 网关使用绑定的服务账号调用 Vertex AI，并在 Google 短期令牌到期前自动刷新。除原有的私有 Bearer 凭证透传模式外，现已支持面向 LensStage 安装用户的**免配置限额免费体验**与**内置语音转写**：

| 路由 | 认证模式 | 说明 |
| --- | --- | --- |
| `GET /health` | 公开 | 健康检查 |
| `GET /v1/trial/quota` | 公开（读取 `X-LensStage-Client-Id` / 客户端 IP） | 查询当前体验配额与 UTC 重置时间 |
| `POST /v1/transcribe` | 私有 Bearer（不限额）或 体验模式（默认 `30 次/设备·日`） | 将端上 WAV/音频经 `gemini-3.1-flash-lite`（`global`）转写为中文导演指令 |
| `POST /v1/chat/completions` | 私有 Bearer（不限额）或 体验模式（默认 `45 次/设备·日`） | 纯文本请求优先经 `DEEPSEEK_API_KEY` 转发 DeepSeek (`deepseek-chat`) 完成 AI 造景/改景（未配置时兜底 `gemini-3-flash-preview`）；含 `image_url` 的多模态白模/布局视觉复核自动混合路由至 Vertex `gemini-3-flash-preview`（`global`） |
| `POST /v1/image` | 私有 Bearer（不限额）或 体验模式（默认 `5 张/设备·日`） | 调用 `gemini-2.5-flash-image` 生成电影剧照 |
| `POST /v1/video` · `/v1/video/status` | **仅限私有 Bearer** | Veo 视频生成不开放免费体验（无密钥时返回 `403 VIDEO_TRIAL_DISABLED`） |

## 限额与开关环境变量

可通过 Cloud Run 环境变量随时调整配额或秒级关闭体验入口（私有 Bearer 模式不受影响）：

- `VERTEX_TEXT_REGION`（默认 `global`，用于文本与语音转写模型；生图/视频仍使用 `VERTEX_REGION`）
- `VERTEX_ASR_MODEL`（默认 `gemini-3.1-flash-lite`）
- `VERTEX_LLM_MODEL`（未配置 DeepSeek 时的兜底，默认 `gemini-3-flash-preview`）
- `DEEPSEEK_API_KEY` / `DEEPSEEK_MODEL`（默认 `deepseek-chat`，推荐绑定 GCP Secret `deepseek-api-key` 让体验造景沿用 DeepSeek）
- `TRIAL_ENABLED`（默认 `1`；设为 `0` 立即关闭所有免费体验接口）
- `TRIAL_VOICE_DAILY` / `TRIAL_VOICE_GLOBAL`（默认 `30` / `600`）
- `TRIAL_LLM_DAILY` / `TRIAL_LLM_GLOBAL`（默认 `45` / `1200`）
- `TRIAL_IMAGE_DAILY` / `TRIAL_IMAGE_GLOBAL`（默认 `5` / `100`）
- `TRIAL_BURST_LIMIT`（默认 `20` 次 / 10 秒 / IP）

## 首次部署

项目需已启用计费。从 `deploy/vertex-proxy` 目录执行以下 Cloud Shell 命令：

```bash
set -e
PROJECT=your-gcp-project-id
REGION=us-central1
SERVICE=lensstage-vertex-proxy
RUNTIME="lensstage-vertex@$PROJECT.iam.gserviceaccount.com"
BUILD="lensstage-build@$PROJECT.iam.gserviceaccount.com"

gcloud services enable run.googleapis.com cloudbuild.googleapis.com artifactregistry.googleapis.com \
  secretmanager.googleapis.com aiplatform.googleapis.com --project="$PROJECT"

gcloud iam service-accounts create lensstage-vertex --project="$PROJECT"
gcloud iam service-accounts create lensstage-build --project="$PROJECT"
gcloud projects add-iam-policy-binding "$PROJECT" --member="serviceAccount:$RUNTIME" \
  --role=roles/aiplatform.user --condition=None
gcloud projects add-iam-policy-binding "$PROJECT" --member="serviceAccount:$BUILD" \
  --role=roles/run.builder --condition=None

python3 -c 'import secrets; import sys; sys.stdout.write(secrets.token_urlsafe(32))' |
  gcloud secrets create lensstage-proxy-key --replication-policy=automatic --data-file=- --project="$PROJECT"
gcloud secrets add-iam-policy-binding lensstage-proxy-key --member="serviceAccount:$RUNTIME" \
  --role=roles/secretmanager.secretAccessor --project="$PROJECT"

NUMBER="$(gcloud projects describe "$PROJECT" --format='value(projectNumber)')"
gcloud run deploy "$SERVICE" --source=. --project="$PROJECT" --region="$REGION" \
  --service-account="$RUNTIME" --build-service-account="projects/$PROJECT/serviceAccounts/$BUILD" \
  --set-secrets=LENSSTAGE_PROXY_KEY=lensstage-proxy-key:latest \
  --set-env-vars="VERTEX_PROJECT_ID=$PROJECT,VERTEX_PROJECT_NUMBER=$NUMBER,VERTEX_REGION=$REGION,TRIAL_ENABLED=1,TRIAL_VOICE_DAILY=30,TRIAL_LLM_DAILY=45,TRIAL_IMAGE_DAILY=5,TRIAL_VOICE_GLOBAL=600,TRIAL_LLM_GLOBAL=1200,TRIAL_IMAGE_GLOBAL=100,TRIAL_BURST_LIMIT=20" \
  --no-invoker-iam-check --min=0 --max=1 --concurrency=8 --timeout=80s
```

## 升级现有 Cloud Run 服务（启用 DeepSeek 造景 + Flash-Lite 语音转写 + 免费体验）

若 `lensstage-vertex-proxy` 已部署，在 `deploy/vertex-proxy` 目录执行（若尚未创建过 `deepseek-api-key` Secret，先执行前两行把你的 DeepSeek API Key 写入 Secret Manager）：

```bash
PROJECT="$(gcloud config get-value project)"
REGION=us-central1
RUNTIME="lensstage-vertex@$PROJECT.iam.gserviceaccount.com"
NUMBER="$(gcloud projects describe "$PROJECT" --format='value(projectNumber)')"

# 仅首次需要：把 DeepSeek API Key 存入 Secret Manager 并授权给运行服务账号
printf '%s' 'YOUR_DEEPSEEK_API_KEY' | gcloud secrets create deepseek-api-key --replication-policy=automatic --data-file=- --project="$PROJECT"
gcloud secrets add-iam-policy-binding deepseek-api-key --member="serviceAccount:$RUNTIME" --role=roles/secretmanager.secretAccessor --project="$PROJECT"

gcloud run deploy lensstage-vertex-proxy --source=. --project="$PROJECT" --region="$REGION" \
  --set-secrets=LENSSTAGE_PROXY_KEY=lensstage-proxy-key:latest,DEEPSEEK_API_KEY=deepseek-api-key:latest \
  --set-env-vars="VERTEX_PROJECT_ID=$PROJECT,VERTEX_PROJECT_NUMBER=$NUMBER,VERTEX_REGION=$REGION,VERTEX_TEXT_REGION=global,VERTEX_ASR_MODEL=gemini-3.1-flash-lite,VERTEX_LLM_MODEL=gemini-3-flash-preview,TRIAL_ENABLED=1,TRIAL_VOICE_DAILY=30,TRIAL_LLM_DAILY=45,TRIAL_IMAGE_DAILY=5,TRIAL_VOICE_GLOBAL=600,TRIAL_LLM_GLOBAL=1200,TRIAL_IMAGE_GLOBAL=100,TRIAL_BURST_LIMIT=20" \
  --no-invoker-iam-check --min=0 --max=1 --concurrency=8 --timeout=80s
```

## 连通性检查与单元测试

```bash
python -B -m unittest discover -s deploy/vertex-proxy -p test_gateway.py
curl -fsS "$URL/health"
curl -fsS "$URL/v1/trial/quota"
```
