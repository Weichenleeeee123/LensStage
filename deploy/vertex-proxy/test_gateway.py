import io
import json
import threading
import unittest
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
from gateway import Gateway, ServiceToken, handler_for


KEY = "a" * 40
CFG = {"LENSSTAGE_PROXY_KEY": KEY, "VERTEX_PROJECT_ID": "test-project",
       "VERTEX_PROJECT_NUMBER": "555123", "VERTEX_REGION": "us-central1"}


class Upstream:
    def __init__(self):
        self.requests = []
        self.reads = 0

    def open(self, req, timeout):
        if req.full_url.startswith("http://metadata.google.internal/"):
            self.reads += 1
            assert req.headers["Metadata-flavor"] == "Google"
            return io.BytesIO(b'{"access_token":"metadata-test-token","expires_in":3600}')
        assert req.headers["Authorization"] == "Bearer metadata-test-token"
        self.requests.append((req.full_url, json.loads(req.data)))
        return io.BytesIO(b'{"result":"upstream"}')


class GatewayTest(unittest.TestCase):
    def setUp(self):
        self.upstream = Upstream()
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), handler_for(Gateway(CFG, self.upstream)))
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05})
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def request(self, path, body=None, key=None):
        connection = HTTPConnection("127.0.0.1", self.server.server_port, timeout=2)
        headers = {"Authorization": "Bearer " + key} if key else {}
        try:
            connection.request("GET" if body is None else "POST", path,
                               None if body is None else json.dumps(body), headers)
            response = connection.getresponse()
            return response.status, json.loads(response.read())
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
        self.assertEqual((200, {"result": "upstream"}), self.request("/v1/image", image, KEY))
        url, body = self.upstream.requests[-1]
        self.assertIn("/projects/test-project/locations/us-central1/", url)
        self.assertTrue(url.endswith("/gemini-2.5-flash-image:generateContent"))
        self.assertEqual(image["contents"], body["contents"])
        self.assertNotIn("candidateCount", body["generationConfig"])

        video = {"instances": [{"image": {}, "lastFrame": {}, "prompt": "push in"}],
                 "parameters": {"sampleCount": 4, "storageUri": "gs://ignored"}}
        self.assertEqual(200, self.request("/v1/video", video, KEY)[0])
        url, body = self.upstream.requests[-1]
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


if __name__ == "__main__":
    unittest.main()
