"""Authenticated LensStage media endpoints for Cloud Run."""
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
METADATA_TOKEN = "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token"
PATHS = {
    "/v1/image": "generateContent",
    "/v1/video": "predictLongRunning",
    "/v1/video/status": "fetchPredictOperation",
}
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


class Gateway:
    def __init__(self, env, opener=None):
        self.key = env["LENSSTAGE_PROXY_KEY"]
        project = env["VERTEX_PROJECT_ID"]
        number = env.get("VERTEX_PROJECT_NUMBER", "")
        region = env.get("VERTEX_REGION", "us-central1")
        image = env.get("VERTEX_IMAGE_MODEL", "gemini-2.5-flash-image")
        video = env.get("VERTEX_VIDEO_MODEL", "veo-3.1-generate-001")
        if not (
            re.fullmatch(r"[A-Za-z0-9_-]{32,128}", self.key)
            and re.fullmatch(r"[a-z][a-z0-9-]{4,28}[a-z0-9]", project)
            and (not number or number.isdecimal())
            and re.fullmatch(r"[a-z]+(?:-[a-z]+)+[0-9]+", region)
            and all(re.fullmatch(r"[a-z][a-z0-9.-]{1,99}", model) for model in (image, video))
        ):
            raise ValueError("Invalid LensStage gateway configuration")
        base = f"https://{region}-aiplatform.googleapis.com/v1/projects/{project}/locations/{region}/publishers/google/models/"
        self.targets = {
            path: base + (image if path == "/v1/image" else video) + ":" + action
            for path, action in PATHS.items()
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
        name = body.get("operationName")
        if not isinstance(name, str) or not self.video_operation.fullmatch(name):
            raise ValueError("Invalid operation name")
        return {"operationName": name}

    def call(self, path, body):
        req = Request(
            self.targets[path], data=json.dumps(body, separators=(",", ":")).encode(),
            headers={
                "Authorization": f"Bearer {self.tokens.get()}",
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
            return code, {"error": "Vertex request failed"}
        if len(response) > MAX_RESPONSE:
            return 502, {"error": "Vertex response too large"}
        return 200, response


def handler_for(gateway):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == "/health":
                self.reply(200, {"status": "ok"})
            else:
                self.reply(404, {"error": "Unknown route"})

        def do_POST(self):
            if self.path not in PATHS:
                return self.reply(404, {"error": "Unknown route"})
            if not gateway.authorized(self.headers.get("Authorization", "")):
                return self.reply(401, {"error": "Unauthorized"})
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if size > MAX_REQUEST:
                    return self.reply(413, {"error": "Request body too large"})
                if size <= 0:
                    return self.reply(400, {"error": "Expected JSON request"})
                payload = gateway.payload(self.path, json.loads(self.rfile.read(size)))
            except (ValueError, OSError):
                return self.reply(400, {"error": "Invalid media request"})
            try:
                code, body = gateway.call(self.path, payload)
            except (URLError, OSError, ValueError, KeyError):
                return self.reply(502, {"error": "Vertex connection unavailable"})
            return self.reply(code, body)

        def reply(self, status, body):
            if not isinstance(body, bytes):
                body = json.dumps(body, separators=(",", ":")).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_request(self, code="-", size="-"):
            route = self.path if self.path in PATHS or self.path == "/health" else "unknown"
            status = int(code) if isinstance(code, HTTPStatus) else code
            print(f"LensStage {self.command} {route} {status}", flush=True)

    return Handler


if __name__ == "__main__":
    server = ThreadingHTTPServer(("0.0.0.0", int(os.environ.get("PORT", "8080"))), handler_for(Gateway(os.environ)))
    server.serve_forever()
