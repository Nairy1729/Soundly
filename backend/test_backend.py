import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from soundly_backend import (
    MAX_IMPORT_BODY, FixtureResolver, ImportErrorDetail, YtDlpResolver,
    create_app, extract_audio, parse_cobalt_response, reel_id,
)

TOKEN = "synthetic-test-credential-0000000000"
AUTH = {"Authorization": f"Bearer {TOKEN}"}
REEL = "https://www.instagram.com/reel/SoundlyFixture/"
IMPORTS = "/api/v1/imports"


class FailedDownload:
    async def retrieve(self, job, source):
        source.write_bytes(b"incomplete")
        raise ImportErrorDetail("download_failed", "The download was interrupted.", 503, True)


class BackendTests(unittest.TestCase):
    def test_missing_audio_retries_with_video_rendition(self):
        selections = []

        class MultipleRenditionResolver(YtDlpResolver):
            def __init__(self):
                pass

            async def retrieve(self, job, source, *, format_selector="bestaudio/best"):
                selections.append(format_selector)
                await FixtureResolver().retrieve(job, source)
                return f"rendition-{len(selections)}"

        async def extract_after_first_rendition(source, output):
            if len(selections) < 3:
                raise ImportErrorDetail("no_audio_track", "Rendition had no audio.")
            return await extract_audio(source, output)

        with tempfile.TemporaryDirectory() as spool, patch(
            "soundly_backend.extract_audio", extract_after_first_rendition
        ), TestClient(create_app(MultipleRenditionResolver(), TOKEN, spool)) as client:
            job_id = client.post(IMPORTS, headers=AUTH, json={"url": REEL}).json()["jobId"]
            job = self.wait(client, job_id)
            self.assertEqual(job["state"], "Completed", job)
            self.assertEqual(len(selections), 3)
            self.assertIn("best[ext=mp4]", selections[1])
            self.assertIn("[format_id!=rendition-1]", selections[1])
            self.assertIn("[format_id!=rendition-1][format_id!=rendition-2]", selections[2])
            self.assertEqual(client.get(job["downloadUrl"], headers=AUTH).status_code, 200)

    def test_public_import_default_matches_production_host(self):
        public = "/api/v1/public/imports"
        production = "soundly-reel-api.onrender.com"
        cases = [
            ({"RENDER_EXTERNAL_HOSTNAME": production}, 422),
            ({"RENDER_EXTERNAL_HOSTNAME": production, "IS_PULL_REQUEST": "true"}, 503),
            ({"RENDER_EXTERNAL_HOSTNAME": production, "VERYA_PUBLIC_IMPORTS": "0"}, 503),
            ({"RENDER_EXTERNAL_HOSTNAME": "staging.onrender.com"}, 503),
            ({"VERYA_PUBLIC_IMPORTS": "1"}, 422),
        ]
        for environment, expected in cases:
            with self.subTest(environment=environment), patch.dict("os.environ", environment, clear=True), \
                    tempfile.TemporaryDirectory() as spool, TestClient(
                        create_app(FixtureResolver(), TOKEN, spool)
                    ) as client:
                self.assertEqual(client.post(public, json={}).status_code, expected)

    def test_public_import_is_opt_in_and_cannot_read_private_jobs(self):
        public = "/api/v1/public/imports"
        with tempfile.TemporaryDirectory() as spool, TestClient(
            create_app(FixtureResolver(), TOKEN, spool, public_imports=False)
        ) as client:
            self.assertEqual(client.post(public, json={"url": REEL}).status_code, 503)
        with tempfile.TemporaryDirectory() as spool, TestClient(
            create_app(FixtureResolver(), TOKEN, spool, public_imports=True)
        ) as client:
            private_id = client.post(IMPORTS, headers=AUTH, json={"url": REEL}).json()["jobId"]
            result = client.post(public, json={"url": REEL})
            self.assertEqual(result.status_code, 202)
            public_id = result.json()["jobId"]
            self.assertNotEqual(private_id, public_id)
            self.assertEqual(client.get(f"{public}/{private_id}").status_code, 404)
            self.assertEqual(client.get(f"{public}/{private_id}/media").status_code, 404)
            self.assertEqual(client.get(f"{IMPORTS}/{public_id}", headers=AUTH).status_code, 404)
            for _ in range(100):
                job = client.get(f"{public}/{public_id}").json()
                if job["state"] in {"Completed", "Failed"}:
                    break
                time.sleep(0.05)
            self.assertEqual(job["state"], "Completed", job)
            self.assertEqual(job["downloadUrl"], f"{public}/{public_id}/media")
            self.assertEqual(client.get(job["downloadUrl"]).headers["Content-Type"], "audio/mp4")

    def test_import_request_limits_and_error_redaction(self):
        with tempfile.TemporaryDirectory() as spool, TestClient(create_app(FixtureResolver(), TOKEN, spool)) as client:
            headers = {**AUTH, "Content-Type": "application/json"}
            response = client.post(IMPORTS, headers={"Content-Type": "application/json"},
                                   content=b" " * (MAX_IMPORT_BODY + 1))
            self.assertEqual(response.status_code, 401)
            chunks = (chunk for chunk in [b" " * MAX_IMPORT_BODY, b" "])
            response = client.post(IMPORTS, headers=headers, content=chunks)
            self.assertEqual(response.status_code, 413)
            marker = "private-client-input"
            response = client.post(IMPORTS, headers=headers, json={"url": {"invalid": marker}})
            self.assertEqual(response.status_code, 422)
            self.assertNotIn(marker, response.text)
            response = client.post(IMPORTS, headers=headers, content=b"{")
            self.assertEqual(response.json()["error"]["code"], "invalid_request")

    def test_url_validation(self):
        self.assertEqual(reel_id(REEL + "?igsh=example"), "SoundlyFixture")
        for url in ["http://www.instagram.com/reel/Test/", "https://instagram.com.evil/reel/Test/",
                    "https://www.instagram.com@localhost/reel/Test/", "https://instagram.com/reels/audio/7/"]:
            with self.assertRaises(ImportErrorDetail):
                reel_id(url)

    def test_cobalt_response(self):
        base = "https://resolver.example"
        expected = base + "/tunnel?id=abc"
        self.assertEqual(parse_cobalt_response(base, {"status": "tunnel", "url": expected}), expected)
        for payload in [{"status": "redirect", "url": expected}, {"status": "tunnel", "url": "http://localhost/tunnel?id=abc"},
                        {"status": "tunnel", "url": base + "/admin?id=abc"}]:
            with self.assertRaises(ImportErrorDetail):
                parse_cobalt_response(base, payload)

    def wait(self, client, job_id):
        for _ in range(100):
            job = client.get(f"{IMPORTS}/{job_id}", headers=AUTH).json()
            if job["state"] in {"Completed", "Failed"}:
                return job
            time.sleep(0.05)
        self.fail("Job did not finish")

    def test_fixture_lifecycle_and_duplicate(self):
        with tempfile.TemporaryDirectory() as spool, TestClient(create_app(FixtureResolver(), TOKEN, spool)) as client:
            self.assertEqual(client.get("/health").status_code, 200)
            self.assertEqual(client.post(IMPORTS, json={"url": REEL}).status_code, 401)
            submitted = client.post(IMPORTS, headers=AUTH, json={"url": REEL})
            self.assertEqual(submitted.status_code, 202)
            job_id = submitted.json()["jobId"]
            duplicate = client.post(IMPORTS, headers=AUTH, json={"url": REEL + "?igsh=1"})
            self.assertEqual(job_id, duplicate.json()["jobId"])
            job = self.wait(client, job_id)
            self.assertEqual(job["state"], "Completed", job)
            self.assertIsNone(job["audioTitle"])
            self.assertEqual(job["caption"], "Soundly synthetic Reel")
            self.assertEqual(client.get(job["downloadUrl"]).status_code, 401)
            media = client.get(job["downloadUrl"], headers=AUTH)
            self.assertEqual(media.headers["Content-Type"], "audio/mp4")
            self.assertEqual(len(media.content), job["fileSize"])
            self.assertEqual(media.content[4:8], b"ftyp")
            self.assertFalse(list(Path(spool).glob("*.source")))

    def test_retryable_failure_and_cleanup(self):
        with tempfile.TemporaryDirectory() as spool, TestClient(create_app(FailedDownload(), TOKEN, spool)) as client:
            job_id = client.post(IMPORTS, headers=AUTH, json={"url": REEL}).json()["jobId"]
            job = self.wait(client, job_id)
            self.assertEqual(job["state"], "Failed")
            self.assertTrue(job["error"]["retryable"])
            self.assertEqual(job["error"]["code"], "download_failed")
            self.assertFalse(list(Path(spool).iterdir()))
            new_id = client.post(IMPORTS, headers=AUTH, json={"url": REEL}).json()["jobId"]
            self.assertNotEqual(job_id, new_id)


if __name__ == "__main__":
    unittest.main()

