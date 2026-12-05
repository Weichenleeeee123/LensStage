# LensStage Vertex AI 代理

Cloud Run 代理使用绑定的服务账号调用 Vertex AI，并在 Google 短期令牌到期前自动刷新。LensStage 用独立的代理访问凭证连接 HTTPS 服务。这个连接方式适合自己的头显或少量受信任的测试设备，每台设备通过设置页填写凭证。应用使用 Android Keystore 加密保存凭证。

## 部署

项目需已启用计费。从这个目录执行以下 Cloud Shell 命令。将 `PROJECT` 换成部署项目的 ID。只上传当前代理目录。测试数据和 Android 应用的 `.env` 无需上传。

```bash
set -e
PROJECT=lensstage-516803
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
  --set-env-vars="VERTEX_PROJECT_ID=$PROJECT,VERTEX_PROJECT_NUMBER=$NUMBER,VERTEX_REGION=$REGION" \
  --no-invoker-iam-check --min-instances=0 --max-instances=1 --concurrency=4 --timeout=80s
```

代理 HTTPS 入口可由头显访问。应用层在转发请求前验证凭证，并检查三个固定的媒体接口。实例数上限约束 Cloud Run 扩容。Gemini 与 Veo 生成仍按项目用量计费。[Cloud Run 服务身份](https://docs.cloud.google.com/run/docs/securing/service-identity) · [Cloud Run 访问控制](https://docs.cloud.google.com/run/docs/securing/managing-access)

## 连通性检查和头显配置

```bash
URL="$(gcloud run services describe "$SERVICE" --project="$PROJECT" \
  --region="$REGION" --format='value(status.url)')"
curl -fsS "$URL/healthz"
curl -sS -o /dev/null -w '%{http_code}\n' -X POST -H 'Content-Type: application/json' \
  -d '{}' "$URL/v1/video"
```

健康检查返回 `{"status":"ok"}`，未携带凭证的调用返回 `401`。在可信终端用 `gcloud secrets versions access latest --secret=lensstage-proxy-key --project="$PROJECT"` 查看代理凭证。然后打开 LensStage 的「⚙ 设置 → Vertex 代理」，填服务 HTTPS 地址和代理凭证。直接连接 Vertex AI 的 OAuth 字段属于原有模式。

本地模拟测试命令为 `python -B -m unittest discover -s deploy/vertex-proxy -p test_gateway.py`。
