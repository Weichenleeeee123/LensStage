"""Authenticated + quota-capped trial LensStage media, LLM & ASR endpoints for Cloud Run."""
import base64
from collections import deque
from datetime import datetime, timedelta, timezone
import hmac
import json
import os
import re
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Lock
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, Request, build_opener


MAX_REQUEST = 24 * 1024 * 1024
MAX_RESPONSE = 31 * 1024 * 1024
MAX_AUDIO_BASE64 = 2_800_000
MAX_CHAT_BYTES = 1024 * 1024
METADATA_TOKEN = "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token"
ALLOWED_AUDIO_MIMES = frozenset({
    "audio/wav", "audio/x-wav", "audio/mp4", "audio/mpeg", "audio/ogg", "audio/webm",
})
DATA_IMAGE_RE = re.compile(r"^data:(image/(?:png|jpeg|jpg|webp));base64,([A-Za-z0-9+/=\r\n]+)$")
CLIENT_ID_RE = re.compile(r"[A-Za-z0-9_-]{8,64}")
TRANSCRIBE_PROMPT = (
    "请准确转写这段语音中的电影场景或导演控制指令（中文或英文）。"
    "只输出纯转写文字，不要加引号、前缀或任何解释；若无清晰人声只输出空字符串。"
)
PATHS = {
    "/v1/image": ("image", "generateContent"),
    "/v1/video": ("video", "predictLongRunning"),
    "/v1/video/status": ("video", "fetchPredictOperation"),
    "/v1/transcribe": ("asr", "generateContent"),
    "/v1/chat/completions": ("llm", "generateContent"),
}
TRIAL_RESOURCE_FOR_PATH = {
    "/v1/transcribe": "voice",
    "/v1/chat/completions": "llm",
    "/v1/image": "image",
}
VIDEO_PATHS = frozenset({"/v1/video", "/v1/video/status"})
VIDEO_SETTINGS = {
    "aspectRatio": "16:9", "resolution": "720p", "sampleCount": 1,
    "durationSeconds": 6, "generateAudio": False,
}
IMAGE_SETTINGS = {
    "responseModalities": ["TEXT", "IMAGE"], "imageConfig": {"aspectRatio": "16:9"},
}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class ServiceToken:
    """Read short-lived Cloud Run service-account tokens and refresh before expiry."""

    def __init__(self, opener, clock=time.monotonic):
        self.opener = opener
        self.clock = clock
        self.lock = Lock()
        self.token = ""
        self.expiration = 0

    def get(self):
        with self.lock:
            now = self.clock()
            if self.token and now < self.expiration:
                return self.token
            req = Request(METADATA_TOKEN, headers={"Metadata-Flavor": "Google"})
            with self.opener.open(req, timeout=8) as result:
                data = json.load(result)
            self.token = data["access_token"]
            self.expiration = now + max(0, int(data["expires_in"]) - 120)
            return self.token


class TrialLimiter:
    """Thread-safe in-memory per-device, per-IP, and global UTC-daily quota + burst limiter."""

    def __init__(self, env, utc_now=None, monotonic_clock=None):
        def int_env(name, default):
            raw = env.get(name, "").strip()
            return max(0, int(raw)) if raw else default

        self.enabled = env.get("TRIAL_ENABLED", "1").strip().lower() not in ("0", "false", "no", "off")
        self.per_device_limits = {
            "voice": int_env("TRIAL_VOICE_DAILY", 30),
            "llm": int_env("TRIAL_LLM_DAILY", 45),
            "image": int_env("TRIAL_IMAGE_DAILY", 5),
            "video": int_env("TRIAL_VIDEO_DAILY", 0),
        }
        self.global_limits = {
            "voice": int_env("TRIAL_VOICE_GLOBAL", 600),
            "llm": int_env("TRIAL_LLM_GLOBAL", 1200),
            "image": int_env("TRIAL_IMAGE_GLOBAL", 100),
            "video": int_env("TRIAL_VIDEO_GLOBAL", 0),
        }
        self.burst_limit = int_env("TRIAL_BURST_LIMIT", 20)
        self.burst_window_sec = 10.0
        self.utc_now = utc_now or (lambda: datetime.now(timezone.utc))
        self.clock = monotonic_clock or time.monotonic
        self.lock = Lock()
        self.current_day = ""
        self.device_usage = {}
        self.ip_usage = {}
        self.global_usage = {}
        self.ip_burst = {}

    def _rollover_locked(self):
        now = self.utc_now()
        day = now.date().isoformat()
        if day != self.current_day:
            self.current_day = day
            self.device_usage.clear()
            self.ip_usage.clear()
            self.global_usage.clear()
        reset_utc = (now.date() + timedelta(days=1)).isoformat() + "T00:00:00Z"
        return day, reset_utc

    def _remaining_locked(self, client_id, client_ip):
        rem = {}
        for res, dev_limit in self.per_device_limits.items():
            g_limit = self.global_limits[res]
            g_used = self.global_usage.get(res, 0)
            i_used = self.ip_usage.get(client_ip, {}).get(res, 0) if client_ip else 0
            d_used = self.device_usage.get(client_id, {}).get(res, 0) if client_id else 0
            rem[res] = max(0, min(dev_limit - d_used, dev_limit - i_used, g_limit - g_used))
        return rem

    def snapshot(self, client_id, client_ip):
        with self.lock:
            _, reset_utc = self._rollover_locked()
            return {
                "enabled": self.enabled,
                "limits": dict(self.per_device_limits),
                "remaining": self._remaining_locked(client_id, client_ip),
                "reset_utc": reset_utc,
            }

    def reserve(self, resource, client_id, client_ip):
        with self.lock:
            day, _ = self._rollover_locked()
            now_mono = self.clock()
            cutoff = now_mono - self.burst_window_sec
            q = self.ip_burst.setdefault(client_ip, deque())
            while q and q[0] <= cutoff:
                q.popleft()
            if len(q) >= self.burst_limit:
                return False, 0, day, {
                    "error": "Too many requests",
                    "code": "TRIAL_BURST_LIMIT",
                }

            g_limit = self.global_limits[resource]
            g_used = self.global_usage.get(resource, 0)
            if g_used >= g_limit:
                return False, 0, day, {
                    "error": "Daily trial quota exceeded",
                    "code": "TRIAL_QUOTA_EXCEEDED",
                    "scope": "global",
                    "resource": resource,
                    "remaining": 0,
                }

            d_limit = self.per_device_limits[resource]
            dev_map = self.device_usage.setdefault(client_id, {})
            ip_map = self.ip_usage.setdefault(client_ip, {})
            d_used = dev_map.get(resource, 0)
            i_used = ip_map.get(resource, 0)
            if d_used >= d_limit or i_used >= d_limit:
                return False, 0, day, {
                    "error": "Daily trial quota exceeded",
                    "code": "TRIAL_QUOTA_EXCEEDED",
                    "scope": "device",
                    "resource": resource,
                    "remaining": 0,
                }

            q.append(now_mono)
            self.global_usage[resource] = g_used + 1
            dev_map[resource] = d_used + 1
            ip_map[resource] = i_used + 1
            remaining = max(0, min(d_limit - (d_used + 1), d_limit - (i_used + 1), g_limit - (g_used + 1)))
            return True, remaining, day, None

    def refund(self, resource, client_id, client_ip, day):
        with self.lock:
            current_day, _ = self._rollover_locked()
            if current_day != day:
                return
            if self.global_usage.get(resource, 0) > 0:
                self.global_usage[resource] -= 1
            dev_map = self.device_usage.get(client_id)
            if dev_map and dev_map.get(resource, 0) > 0:
                dev_map[resource] -= 1
            ip_map = self.ip_usage.get(client_ip)
            if ip_map and ip_map.get(resource, 0) > 0:
                ip_map[resource] -= 1


def _openai_content_to_parts(content):
    if isinstance(content, str):
        return ([{"text": content}] if content else []), content
    if not isinstance(content, list):
        raise ValueError("Invalid message content")
    parts = []
    texts = []
    for item in content:
        if not isinstance(item, dict):
            raise ValueError("Invalid content part")
        ptype = item.get("type")
        if ptype == "text":
            txt = item.get("text")
            if not isinstance(txt, str):
                raise ValueError("Invalid text part")
            if txt:
                parts.append({"text": txt})
                texts.append(txt)
        elif ptype == "image_url":
            img_obj = item.get("image_url")
            url = img_obj.get("url") if isinstance(img_obj, dict) else None
            if not isinstance(url, str):
                raise ValueError("Invalid image_url")
            m = DATA_IMAGE_RE.fullmatch(url.strip())
            if not m:
                raise ValueError("Only inline base64 data URLs are allowed")
            mime = "image/jpeg" if m.group(1) == "image/jpg" else m.group(1)
            b64 = m.group(2).replace("\r", "").replace("\n", "")
            parts.append({"inlineData": {"mimeType": mime, "data": b64}})
        else:
            raise ValueError("Unsupported content part type")
    return parts, "\n".join(texts)


def _messages_have_image(messages):
    for msg in messages:
        if not isinstance(msg, dict):
            continue
        content = msg.get("content")
        if isinstance(content, list):
            for item in content:
                if isinstance(item, dict) and item.get("type") == "image_url":
                    return True
    return False


def _extract_gemini_text(raw_bytes):
    data = json.loads(raw_bytes)
    candidates = data.get("candidates")
    if not isinstance(candidates, list) or not candidates:
        raise ValueError("Missing candidates")
    parts = candidates[0].get("content", {}).get("parts", [])
    chunks = [
        p.get("text", "")
        for p in parts
        if isinstance(p, dict) and not p.get("thought") and isinstance(p.get("text"), str)
    ]
    return "".join(chunks)


class Gateway:
    def __init__(self, env, opener=None, utc_now=None, monotonic_clock=None):
        self.key = env["LENSSTAGE_PROXY_KEY"]
        project = env["VERTEX_PROJECT_ID"]
        number = env.get("VERTEX_PROJECT_NUMBER", "")
        region = env.get("VERTEX_REGION", "us-central1")
        text_region = env.get("VERTEX_TEXT_REGION", "global").strip()
        image = env.get("VERTEX_IMAGE_MODEL", "gemini-2.5-flash-image")
        video = env.get("VERTEX_VIDEO_MODEL", "veo-3.1-generate-001")
        llm = env.get("VERTEX_LLM_MODEL", "gemini-3-flash-preview")
        asr = env.get("VERTEX_ASR_MODEL", "gemini-3.1-flash-lite")
        self.deepseek_key = env.get("DEEPSEEK_API_KEY", "").strip()
        self.deepseek_model = env.get("DEEPSEEK_MODEL", "deepseek-chat").strip()
        self.deepseek_base = env.get("DEEPSEEK_BASE", "https://api.deepseek.com").strip().rstrip("/")
        if not (
            re.fullmatch(r"[A-Za-z0-9_-]{32,128}", self.key)
            and re.fullmatch(r"[a-z][a-z0-9-]{4,28}[a-z0-9]", project)
            and (not number or number.isdecimal())
            and re.fullmatch(r"[a-z]+(?:-[a-z]+)+[0-9]+", region)
            and re.fullmatch(r"global|[a-z]+(?:-[a-z]+)+[0-9]+", text_region)
            and all(re.fullmatch(r"[a-z][a-z0-9.-]{1,99}", model) for model in (image, video, llm, asr))
            and re.fullmatch(r"[A-Za-z0-9._-]{1,64}", self.deepseek_model)
            and self.deepseek_base.startswith("https://")
        ):
            raise ValueError("Invalid LensStage gateway configuration")

        def vertex_base(loc):
            host = "aiplatform.googleapis.com" if loc == "global" else f"{loc}-aiplatform.googleapis.com"
            return f"https://{host}/v1/projects/{project}/locations/{loc}/publishers/google/models/"

        kind_region = {"image": region, "video": region, "llm": text_region, "asr": text_region}
        models = {"image": image, "video": video, "llm": llm, "asr": asr}
        self.targets = {
            path: vertex_base(kind_region[kind]) + models[kind] + ":" + action
            for path, (kind, action) in PATHS.items()
        }
        prefixes = [
            f"projects/{project_key}/locations/{region}/publishers/google/models/{video}/operations/"
            for project_key in (project, number) if project_key
        ]
        self.video_operation = re.compile(
            "(?:" + "|".join(map(re.escape, prefixes)) + r")[A-Za-z0-9_-]{1,128}"
        )
        self.opener = opener or build_opener(NoRedirect())
        self.tokens = ServiceToken(self.opener)
        self.limiter = TrialLimiter(env, utc_now=utc_now, monotonic_clock=monotonic_clock)

    @property
    def uses_deepseek(self):
        return bool(self.deepseek_key)

    def authorized(self, header):
        return hmac.compare_digest(header.encode("utf-8"), ("Bearer " + self.key).encode("ascii"))

    def payload(self, path, body):
        if not isinstance(body, dict):
            raise ValueError("Expected an object")
        if path == "/v1/image":
            content = body.get("contents")
            if not isinstance(content, list) or len(content) != 1 or not isinstance(content[0], dict):
                raise ValueError("Expected one image prompt")
            return {"contents": content, "generationConfig": IMAGE_SETTINGS}
        if path == "/v1/video":
            instances = body.get("instances")
            if not isinstance(instances, list) or len(instances) != 1 or not isinstance(instances[0], dict):
                raise ValueError("Expected one video instance")
            if not all(name in instances[0] for name in ("prompt", "image")):
                raise ValueError("Expected a prompt and first frame")
            frames = {k: v for k, v in instances[0].items() if k in ("prompt", "image", "lastFrame")}
            parameters = body.get("parameters")
            duration = parameters.get("durationSeconds", 6) if isinstance(parameters, dict) else 6
            if type(duration) is not int or duration not in (4, 6, 8):
                raise ValueError("Expected a Veo duration of 4, 6, or 8 seconds")
            return {"instances": [frames], "parameters": {**VIDEO_SETTINGS, "durationSeconds": duration}}
        if path == "/v1/video/status":
            name = body.get("operationName")
            if not isinstance(name, str) or not self.video_operation.fullmatch(name):
                raise ValueError("Invalid operation name")
            return {"operationName": name}
        if path == "/v1/transcribe":
            mime = body.get("mimeType", "audio/wav")
            if not isinstance(mime, str) or mime not in ALLOWED_AUDIO_MIMES:
                raise ValueError("Unsupported audio MIME type")
            audio_b64 = body.get("audioBase64")
            if not isinstance(audio_b64, str) or not (0 < len(audio_b64) <= MAX_AUDIO_BASE64):
                raise ValueError("Invalid audioBase64 size")
            raw_audio = base64.b64decode(audio_b64, validate=True)
            if not raw_audio:
                raise ValueError("Empty audio payload")
            return {
                "contents": [{
                    "role": "user",
                    "parts": [
                        {"text": TRANSCRIBE_PROMPT},
                        {"inlineData": {"mimeType": mime, "data": audio_b64}},
                    ],
                }],
                "generationConfig": {
                    "temperature": 0.0,
                    "maxOutputTokens": 256,
                    "thinkingConfig": {"thinkingBudget": 0},
                },
            }
        if path == "/v1/chat/completions":
            messages = body.get("messages")
            if not isinstance(messages, list) or not (1 <= len(messages) <= 12):
                raise ValueError("Expected 1 to 12 chat messages")
            if len(json.dumps(messages, ensure_ascii=False).encode("utf-8")) > MAX_CHAT_BYTES:
                raise ValueError("Chat payload too large")
            raw_max = body.get("max_tokens", 2048)
            if type(raw_max) is not int:
                raise ValueError("Invalid max_tokens")
            max_tokens = max(64, min(6144, raw_max))
            resp_fmt = body.get("response_format")
            json_mode = isinstance(resp_fmt, dict) and resp_fmt.get("type") == "json_object"

            if self.uses_deepseek and not _messages_have_image(messages):
                out_messages = []
                has_non_system = False
                for msg in messages:
                    if not isinstance(msg, dict):
                        raise ValueError("Invalid message object")
                    role = msg.get("role")
                    if role not in ("system", "user", "assistant"):
                        raise ValueError("Unsupported message role")
                    _, text_only = _openai_content_to_parts(msg.get("content", ""))
                    if text_only:
                        out_messages.append({"role": role, "content": text_only})
                        if role != "system":
                            has_non_system = True
                if not has_non_system:
                    raise ValueError("No non-system messages supplied")
                ds_req = {
                    "model": self.deepseek_model,
                    "messages": out_messages,
                    "max_tokens": max_tokens,
                }
                if json_mode:
                    ds_req["response_format"] = {"type": "json_object"}
                return ds_req

            system_texts = []
            contents = []
            for msg in messages:
                if not isinstance(msg, dict):
                    raise ValueError("Invalid message object")
                role = msg.get("role")
                parts, sys_text = _openai_content_to_parts(msg.get("content", ""))
                if role == "system":
                    if sys_text:
                        system_texts.append(sys_text)
                elif role in ("user", "assistant"):
                    if parts:
                        contents.append({"role": "user" if role == "user" else "model", "parts": parts})
                else:
                    raise ValueError("Unsupported message role")
            if not contents:
                raise ValueError("No non-system messages supplied")
            gen_cfg = {
                "temperature": 0.4,
                "maxOutputTokens": max_tokens,
                "thinkingConfig": {"thinkingBudget": 0},
            }
            if json_mode:
                gen_cfg["responseMimeType"] = "application/json"
            vertex_req = {"contents": contents, "generationConfig": gen_cfg}
            if system_texts:
                vertex_req["systemInstruction"] = {"parts": [{"text": "\n".join(system_texts)}]}
            return vertex_req
        raise ValueError("Unknown path")

    def call(self, path, body):
        if path == "/v1/chat/completions" and self.uses_deepseek and "messages" in body:
            target = f"{self.deepseek_base}/chat/completions"
            bearer = self.deepseek_key
        else:
            target = self.targets[path]
            bearer = self.tokens.get()
        req = Request(
            target, data=json.dumps(body, separators=(",", ":")).encode(),
            headers={
                "Authorization": f"Bearer {bearer}",
                "Content-Type": "application/json",
            },
        )
        try:
            with self.opener.open(req, timeout=70) as result:
                response = result.read(MAX_RESPONSE + 1)
        except HTTPError as error:
            # Keep provider HTTP status useful to LensStage without relaying error bodies.
            with error:
                code = error.code if error.code in (400, 403, 404, 429, 500, 503, 504) else 502
            return code, {"error": "Upstream request failed"}
        if len(response) > MAX_RESPONSE:
            return 502, {"error": "Upstream response too large"}
        return 200, response


def handler_for(gateway):
    class Handler(BaseHTTPRequestHandler):
        def _client_ip(self):
            xff = self.headers.get("X-Forwarded-For", "").strip()
            if xff:
                candidate = xff.split(",")[-1].strip()
                if candidate:
                    return candidate
            return self.client_address[0] if self.client_address else ""

        def _valid_client_id(self):
            raw = self.headers.get("X-LensStage-Client-Id", "").strip()
            return raw if CLIENT_ID_RE.fullmatch(raw) else ""

        def do_GET(self):
            if self.path == "/health":
                self.reply(200, {"status": "ok"})
            elif self.path == "/v1/trial/quota":
                snap = gateway.limiter.snapshot(self._valid_client_id(), self._client_ip())
                self.reply(200, snap)
            else:
                self.reply(404, {"error": "Unknown route"})

        def do_POST(self):
            if self.path not in PATHS:
                return self.reply(404, {"error": "Unknown route"})
            auth_header = self.headers.get("Authorization", "")
            client_id = self._valid_client_id()
            if auth_header:
                if not gateway.authorized(auth_header):
                    return self.reply(401, {"error": "Unauthorized"})
                trial_resource = None
            else:
                if self.path in VIDEO_PATHS:
                    if client_id:
                        return self.reply(403, {"error": "Video trial disabled", "code": "VIDEO_TRIAL_DISABLED"})
                    return self.reply(401, {"error": "Unauthorized"})
                trial_resource = TRIAL_RESOURCE_FOR_PATH.get(self.path)
                if trial_resource is None or not client_id:
                    return self.reply(401, {"error": "Unauthorized"})
                if not gateway.limiter.enabled:
                    return self.reply(403, {"error": "Trial disabled", "code": "TRIAL_DISABLED"})

            try:
                size = int(self.headers.get("Content-Length", "0"))
                if size > MAX_REQUEST:
                    return self.reply(413, {"error": "Request body too large"})
                if size <= 0:
                    return self.reply(400, {"error": "Expected JSON request"})
                payload = gateway.payload(self.path, json.loads(self.rfile.read(size)))
            except (ValueError, OSError):
                return self.reply(400, {"error": "Invalid request"})

            reserved_day = None
            remaining = None
            client_ip = self._client_ip()
            if trial_resource is not None:
                ok, remaining, reserved_day, deny = gateway.limiter.reserve(trial_resource, client_id, client_ip)
                if not ok:
                    return self.reply(429, deny)

            try:
                code, body = gateway.call(self.path, payload)
            except (URLError, OSError, ValueError, KeyError):
                if trial_resource is not None:
                    gateway.limiter.refund(trial_resource, client_id, client_ip, reserved_day)
                return self.reply(502, {"error": "Vertex connection unavailable"})

            if code >= 500:
                if trial_resource is not None:
                    gateway.limiter.refund(trial_resource, client_id, client_ip, reserved_day)
                return self.reply(code, body)

            extra_headers = {"X-LensStage-Quota-Remaining": str(remaining)} if remaining is not None else None
            if code == 200 and self.path == "/v1/transcribe":
                try:
                    transcript = _extract_gemini_text(body).strip().strip('"').strip("'")
                except (ValueError, KeyError, IndexError):
                    return self.reply(502, {"error": "Invalid Vertex response"})
                out = {"text": transcript}
                if remaining is not None:
                    out["remaining"] = remaining
                return self.reply(200, out, extra_headers=extra_headers)
            if code == 200 and self.path == "/v1/chat/completions":
                if "messages" in payload:
                    try:
                        parsed = json.loads(body)
                        content = parsed["choices"][0]["message"]["content"]
                        if not isinstance(content, str):
                            raise ValueError("Missing DeepSeek content")
                    except (ValueError, KeyError, IndexError, TypeError):
                        return self.reply(502, {"error": "Invalid DeepSeek response"})
                    return self.reply(200, body, extra_headers=extra_headers)
                try:
                    text = _extract_gemini_text(body)
                except (ValueError, KeyError, IndexError):
                    return self.reply(502, {"error": "Invalid Vertex response"})
                return self.reply(200, {"choices": [{"message": {"role": "assistant", "content": text}}]}, extra_headers=extra_headers)

            return self.reply(code, body, extra_headers=extra_headers)

        def reply(self, status, body, extra_headers=None):
            if not isinstance(body, bytes):
                body = json.dumps(body, separators=(",", ":")).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            if extra_headers:
                for k, v in extra_headers.items():
                    self.send_header(k, v)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_request(self, code="-", size="-"):
            route = self.path if self.path in PATHS or self.path in ("/health", "/v1/trial/quota") else "unknown"
            status = int(code) if isinstance(code, HTTPStatus) else code
            print(f"LensStage {self.command} {route} {status}", flush=True)

    return Handler


if __name__ == "__main__":
    server = ThreadingHTTPServer(("0.0.0.0", int(os.environ.get("PORT", "8080"))), handler_for(Gateway(os.environ)))
    server.serve_forever()
