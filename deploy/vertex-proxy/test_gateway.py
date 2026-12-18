from datetime import datetime, timezone
import io
import json
import threading
import unittest
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
from urllib.error import HTTPError
from gateway import Gateway, ServiceToken, handler_for


KEY = "a" * 40
CID = "client-device-123456"
CFG = {"LENSSTAGE_PROXY_KEY": KEY, "VERTEX_PROJECT_ID": "test-project",
       "VERTEX_PROJECT_NUMBER": "555123", "VERTEX_REGION": "us-central1"}


class Upstream:
    def __init__(self):
        self.requests = []
        self.reads = 0
        self.next_response = b'{"result":"upstream"}'
        self.next_error = None

    def open(self, req, timeout):
        if req.full_url.startswith("http://metadata.google.internal/"):
            self.reads += 1
            assert req.headers["Metadata-flavor"] == "Google"
            return io.BytesIO(b'{"access_token":"metadata-test-token","expires_in":3600}')
        if not req.full_url.startswith("https://api.deepseek.com/"):
            assert req.headers["Authorization"] == "Bearer metadata-test-token"
        self.requests.append((req.full_url, json.loads(req.data), dict(req.headers)))
        if self.next_error is not None:
            err = self.next_error
            self.next_error = None
            raise err
        return io.BytesIO(self.next_response)


class GatewayTest(unittest.TestCase):
    def setUp(self):
        self.now_utc = [datetime(2026, 12, 8, 12, 0, tzinfo=timezone.utc)]
        self.now_mono = [100.0]
        self.upstream = Upstream()
        gw = Gateway(CFG, self.upstream, utc_now=lambda: self.now_utc[0], monotonic_clock=lambda: self.now_mono[0])
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), handler_for(gw))
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05})
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def request(self, path, body=None, key=None, client_id=None, xff=None):
        connection = HTTPConnection("127.0.0.1", self.server.server_port, timeout=2)
        headers = {}
        if key:
            headers["Authorization"] = "Bearer " + key
        if client_id:
            headers["X-LensStage-Client-Id"] = client_id
        if xff:
            headers["X-Forwarded-For"] = xff
        try:
            connection.request("GET" if body is None else "POST", path,
                               None if body is None else json.dumps(body), headers)
            response = connection.getresponse()
            return response.status, json.loads(response.read()), dict(response.getheaders())
        finally:
            connection.close()

    def test_health_auth_and_endpoint_allowlist(self):
        self.assertEqual(200, self.request("/health")[0])
        self.assertEqual(401, self.request("/v1/image", {})[0])
        self.assertEqual(401, self.request("/v1/video", {}, "wrong")[0])
        self.assertEqual(404, self.request("/v1/projects", {}, KEY)[0])
        self.assertEqual(0, self.upstream.reads)
        self.assertEqual([], self.upstream.requests)

    def test_image_and_video_are_scoped_to_the_configured_models(self):
        image = {"contents": [{"parts": [{"text": "open gate"}, {"inlineData": {"data": "YQ=="}}]}],
                 "generationConfig": {"candidateCount": 999}}
        status, data, _ = self.request("/v1/image", image, KEY)
        self.assertEqual((200, {"result": "upstream"}), (status, data))
        url, body, _ = self.upstream.requests[-1]
        self.assertIn("/projects/test-project/locations/us-central1/", url)
        self.assertTrue(url.endswith("/gemini-2.5-flash-image:generateContent"))
        self.assertEqual(image["contents"], body["contents"])
        self.assertNotIn("candidateCount", body["generationConfig"])

        video = {"instances": [{"image": {}, "lastFrame": {}, "prompt": "push in"}],
                 "parameters": {"sampleCount": 4, "storageUri": "gs://ignored"}}
        self.assertEqual(200, self.request("/v1/video", video, KEY)[0])
        url, body, _ = self.upstream.requests[-1]
        self.assertTrue(url.endswith("/veo-3.1-generate-001:predictLongRunning"))
        self.assertIn("lastFrame", body["instances"][0])
        self.assertEqual(1, body["parameters"]["sampleCount"])
        self.assertNotIn("storageUri", body["parameters"])

        prefix = "locations/us-central1/publishers/google/models/veo-3.1-generate-001/operations"
        self.assertEqual(400, self.request("/v1/video/status", {"operationName": f"projects/other/{prefix}/xyz"}, KEY)[0])
        for project in ("test-project", "555123"):
            self.assertEqual(200, self.request("/v1/video/status", {"operationName": f"projects/{project}/{prefix}/xyz"}, KEY)[0])
            self.assertTrue(self.upstream.requests[-1][0].endswith(":fetchPredictOperation"))
        self.assertEqual(4, len(self.upstream.requests))
        self.assertEqual(1, self.upstream.reads)

    def test_metadata_token_refreshes_before_expiry(self):
        now = [10]
        token = ServiceToken(self.upstream, clock=lambda: now[0])
        token.get()
        now[0] += 3450
        token.get()
        self.assertEqual(1, self.upstream.reads)
        now[0] += 40
        token.get()
        self.assertEqual(2, self.upstream.reads)

    def test_video_duration_preserves_supported_client_value(self):
        video = {"instances": [{"image": {}, "lastFrame": {}, "prompt": "pull back"}],
                 "parameters": {"durationSeconds": 4}}
        self.assertEqual(200, self.request("/v1/video", video, KEY)[0])
        self.assertEqual(4, self.upstream.requests[-1][1]["parameters"]["durationSeconds"])
        video["parameters"]["durationSeconds"] = 3
        self.assertEqual(400, self.request("/v1/video", video, KEY)[0])

    def test_trial_quota_snapshot_and_transcribe_skip_thoughts(self):
        status, quota, _ = self.request("/v1/trial/quota", client_id=CID)
        self.assertEqual(200, status)
        self.assertTrue(quota["enabled"])
        self.assertEqual({"voice": 30, "llm": 45, "image": 5, "video": 0}, quota["limits"])
        self.assertEqual(quota["limits"], quota["remaining"])

        self.upstream.next_response = json.dumps({
            "candidates": [{"content": {"parts": [
                {"thought": True, "text": "internal chain"},
                {"text": ' "把灯光调暗换成暖黄" '},
            ]}}]
        }).encode()
        st, body, hdrs = self.request("/v1/transcribe", {"audioBase64": "UklGRg==", "mimeType": "audio/wav"}, client_id=CID)
        self.assertEqual(200, st)
        self.assertEqual("把灯光调暗换成暖黄", body["text"])
        self.assertEqual(29, body["remaining"])
        self.assertEqual("29", hdrs["X-LensStage-Quota-Remaining"])
        url, req_body, _ = self.upstream.requests[-1]
        self.assertEqual("https://aiplatform.googleapis.com/v1/projects/test-project/locations/global/publishers/google/models/gemini-3.1-flash-lite:generateContent", url)
        self.assertEqual(0, req_body["generationConfig"]["thinkingConfig"]["thinkingBudget"])

        self.assertEqual(400, self.request("/v1/transcribe", {"audioBase64": "YQ==", "mimeType": "audio/flac"}, client_id=CID)[0])

    def test_chat_completions_translates_openai_to_gemini(self):
        self.upstream.next_response = json.dumps({
            "candidates": [{"content": {"parts": [
                {"thought": True, "text": "ignore"},
                {"text": '{"style":"RAIN"}'},
            ]}}]
        }).encode()
        req = {
            "model": "deepseek-chat",
            "max_tokens": 1600,
            "response_format": {"type": "json_object"},
            "messages": [
                {"role": "system", "content": "sys prompt"},
                {"role": "user", "content": [
                    {"type": "text", "text": "雨夜古亭"},
                    {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,/9j/4AAQ"}},
                ]},
            ],
        }
        st, resp, hdrs = self.request("/v1/chat/completions", req, client_id=CID)
        self.assertEqual(200, st)
        self.assertEqual('{"style":"RAIN"}', resp["choices"][0]["message"]["content"])
        self.assertEqual("44", hdrs["X-LensStage-Quota-Remaining"])
        url, gbody, _ = self.upstream.requests[-1]
        self.assertEqual("https://aiplatform.googleapis.com/v1/projects/test-project/locations/global/publishers/google/models/gemini-3-flash-preview:generateContent", url)
        self.assertEqual("sys prompt", gbody["systemInstruction"]["parts"][0]["text"])
        self.assertEqual("application/json", gbody["generationConfig"]["responseMimeType"])
        self.assertEqual(1600, gbody["generationConfig"]["maxOutputTokens"])
        self.assertEqual("image/jpeg", gbody["contents"][0]["parts"][1]["inlineData"]["mimeType"])

    def test_image_trial_quota_ip_limit_refund_and_utc_rollover(self):
        image = {"contents": [{"parts": [{"text": "courtyard"}]}]}
        for i in range(5):
            self.now_mono[0] += 15.0
            st, _, _ = self.request("/v1/image", image, client_id=CID, xff="203.0.113.10")
            self.assertEqual(200, st)

        # Even if attacker rotates client_id, same IP still blocks on 6th call
        self.now_mono[0] += 15.0
        st, deny, _ = self.request("/v1/image", image, client_id="rotated-id-99999", xff="1.2.3.4, 203.0.113.10")
        self.assertEqual(429, st)
        self.assertEqual("TRIAL_QUOTA_EXCEEDED", deny["code"])
        self.assertEqual("device", deny["scope"])

        # Next UTC day resets counters; upstream 503 refunds quota
        self.now_utc[0] = datetime(2026, 12, 9, 0, 1, tzinfo=timezone.utc)
        self.now_mono[0] += 15.0
        self.upstream.next_error = HTTPError("https://v", 503, "unavailable", {}, io.BytesIO(b""))
        st, _, _ = self.request("/v1/image", image, client_id=CID, xff="203.0.113.10")
        self.assertEqual(503, st)
        _, quota, _ = self.request("/v1/trial/quota", client_id=CID, xff="203.0.113.10")
        self.assertEqual(5, quota["remaining"]["image"])

    def test_video_blocked_for_trial_and_kill_switch(self):
        st, deny, _ = self.request("/v1/video", {"instances": [{"prompt": "p", "image": {}}]}, client_id=CID)
        self.assertEqual(403, st)
        self.assertEqual("VIDEO_TRIAL_DISABLED", deny["code"])
        self.assertEqual(403, self.request("/v1/video/status", {"operationName": "projects/test-project/locations/us-central1/publishers/google/models/veo-3.1-generate-001/operations/1"}, client_id=CID)[0])

        # Global daily cap = 2 blocks across all devices
        gw2 = Gateway({**CFG, "TRIAL_IMAGE_GLOBAL": "2", "TRIAL_ENABLED": "1"}, self.upstream)
        srv2 = ThreadingHTTPServer(("127.0.0.1", 0), handler_for(gw2))
        t2 = threading.Thread(target=srv2.serve_forever, kwargs={"poll_interval": 0.05})
        t2.start()
        try:
            def req2(cid, xff, key=None):
                c = HTTPConnection("127.0.0.1", srv2.server_port, timeout=2)
                h = {"X-LensStage-Client-Id": cid, "X-Forwarded-For": xff}
                if key:
                    h["Authorization"] = "Bearer " + key
                c.request("POST", "/v1/image", json.dumps({"contents": [{"parts": [{"text": "a"}]}]}), h)
                r = c.getresponse()
                return r.status, json.loads(r.read())
            self.assertEqual(200, req2("device-aaa111", "10.0.0.1")[0])
            self.assertEqual(200, req2("device-bbb222", "10.0.0.2")[0])
            st_g, body_g = req2("device-ccc333", "10.0.0.3")
            self.assertEqual(429, st_g)
            self.assertEqual("global", body_g["scope"])
            # Private Bearer still works when trial is disabled or global capped
            gw2.limiter.enabled = False
            self.assertEqual(403, req2("device-ddd444", "10.0.0.4")[0])
            self.assertEqual(200, req2("device-ddd444", "10.0.0.4", key=KEY)[0])
        finally:
            srv2.shutdown()
            srv2.server_close()
            t2.join()

    def test_chat_completions_uses_deepseek_when_key_configured(self):
        ds_upstream = Upstream()
        ds_upstream.next_response = json.dumps({
            "choices": [{"message": {"role": "assistant", "content": '{"style":"RAIN"}'}}]
        }).encode()
        gw_ds = Gateway({**CFG, "DEEPSEEK_API_KEY": "sk-deepseek-test"}, ds_upstream)
        srv_ds = ThreadingHTTPServer(("127.0.0.1", 0), handler_for(gw_ds))
        t_ds = threading.Thread(target=srv_ds.serve_forever, kwargs={"poll_interval": 0.05})
        t_ds.start()
        try:
            def req_ds(body):
                c = HTTPConnection("127.0.0.1", srv_ds.server_port, timeout=2)
                c.request("POST", "/v1/chat/completions", json.dumps(body), {"X-LensStage-Client-Id": CID})
                r = c.getresponse()
                return r.status, json.loads(r.read()), dict(r.getheaders())

            text_payload = {
                "model": "ignored-client-model",
                "max_tokens": 5000,
                "response_format": {"type": "json_object"},
                "messages": [
                    {"role": "system", "content": "sys"},
                    {"role": "user", "content": "雨夜古亭"},
                ],
            }
            st, resp, hdrs = req_ds(text_payload)
            self.assertEqual(200, st)
            self.assertEqual('{"style":"RAIN"}', resp["choices"][0]["message"]["content"])
            self.assertEqual("44", hdrs["X-LensStage-Quota-Remaining"])
            self.assertEqual(0, ds_upstream.reads)  # Zero GCP metadata token fetches
            url, forwarded, up_hdrs = ds_upstream.requests[-1]
            self.assertEqual("https://api.deepseek.com/chat/completions", url)
            self.assertEqual("Bearer sk-deepseek-test", up_hdrs["Authorization"])
            self.assertEqual("deepseek-chat", forwarded["model"])
            self.assertEqual(5000, forwarded["max_tokens"])
            self.assertEqual({"type": "json_object"}, forwarded["response_format"])
            self.assertEqual("雨夜古亭", forwarded["messages"][1]["content"])

            # Multimodal chat containing image_url hybrid-routes to Vertex Gemini even when DeepSeek key is configured
            ds_upstream.next_response = json.dumps({
                "candidates": [{"content": {"parts": [
                    {"text": '{"code":"123456","score":85,"finding":"布局自然","updates":[]}'}
                ]}}]
            }).encode()
            vision_payload = {
                "model": "ignored-client-model",
                "max_tokens": 700,
                "response_format": {"type": "json_object"},
                "messages": [
                    {"role": "user", "content": [
                        {"type": "text", "text": "review sheet"},
                        {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,/9j/4AAQ"}},
                    ]},
                ],
            }
            st_v, resp_v, hdrs_v = req_ds(vision_payload)
            self.assertEqual(200, st_v)
            self.assertEqual("43", hdrs_v["X-LensStage-Quota-Remaining"])
            self.assertEqual(1, ds_upstream.reads)
            vurl, vbody, vhdrs = ds_upstream.requests[-1]
            self.assertTrue(vurl.endswith("/gemini-3-flash-preview:generateContent"))
            self.assertEqual("Bearer metadata-test-token", vhdrs["Authorization"])
            self.assertEqual("image/jpeg", vbody["contents"][0]["parts"][1]["inlineData"]["mimeType"])
            self.assertIn("123456", resp_v["choices"][0]["message"]["content"])

            ds_upstream.next_error = HTTPError("https://api.deepseek.com", 503, "down", {}, io.BytesIO(b""))
            st_err, _, _ = req_ds(text_payload)
            self.assertEqual(503, st_err)
            snap = gw_ds.limiter.snapshot(CID, "127.0.0.1")
            self.assertEqual(43, snap["remaining"]["llm"])  # 503 error refunded cleanly
        finally:
            srv_ds.shutdown()
            srv_ds.server_close()
            t_ds.join()


if __name__ == "__main__":
    unittest.main()
