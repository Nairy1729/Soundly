import asyncio
from collections import deque
from contextlib import asynccontextmanager
from dataclasses import dataclass
import hmac
import json
import logging
import os
from pathlib import Path
import re
import shutil
import time
from typing import Protocol
from urllib.parse import urlsplit
from uuid import uuid4

from dotenv import load_dotenv
from fastapi import Depends, FastAPI, Header, Request, Response
from fastapi.responses import FileResponse, JSONResponse
import httpx
from pydantic import BaseModel, Field, ValidationError

ROOT = Path(__file__).resolve().parent
load_dotenv(ROOT / ".env")
MAX_BYTES = 64 * 1024 * 1024
MAX_IMPORT_BODY = 16 * 1024
TTL = 1800
MAX_IMPORTS_PER_HOUR = 20
MAX_IMPORTS_PER_DAY = 100
CODE = re.compile(r"[A-Za-z0-9_-]{1,32}")
logger = logging.getLogger("soundly")


class ImportErrorDetail(Exception):
    def __init__(self, code, message, status=422, retryable=False):
        self.code, self.message, self.status, self.retryable = code, message, status, retryable


def reel_id(value):
    parts = reel_parts(value)
    if parts:
        return parts[1]
    raise ImportErrorDetail("invalid_reel", "Share an Instagram video permalink.")


def reel_parts(value):
    try:
        url = urlsplit(value)
        match = re.fullmatch(r"/(reel|reels|p)/([A-Za-z0-9_-]{1,32})/?", url.path)
        if url.scheme == "https" and url.netloc.lower() in {"www.instagram.com", "instagram.com", "m.instagram.com"} and match:
            route = "p" if match[1] == "p" else "reel"
            return route, match[2]
    except ValueError:
        pass
    return None


def origin(url):
    parsed = urlsplit(url)
    return parsed.scheme, parsed.hostname, parsed.port or (443 if parsed.scheme == "https" else 80)


def checked_tunnel(base, destination):
    try:
        candidate = urlsplit(destination)
        if (origin(destination) == origin(base) and not candidate.username and not candidate.password
                and candidate.path == "/tunnel" and candidate.query and not candidate.fragment
                and "\\" not in destination and not any(c.isspace() for c in destination)):
            return destination
    except (ValueError, TypeError):
        pass
    raise ImportErrorDetail("unsafe_provider_response", "The provider did not return a trusted media tunnel.")


@dataclass
class Job:
    id: str
    reel_id: str
    route: str = "reel"
    state: str = "Queued"
    creator: str | None = None
    caption: str | None = None
    audio_title: str | None = None
    artist: str | None = None
    size: int | None = None
    duration: int | None = None
    finished_at: float = 0
    error: dict | None = None


class Resolver(Protocol):
    async def retrieve(self, job: Job, source: Path) -> str | None: ...


class FixtureResolver:
    async def retrieve(self, job, source):
        if job.reel_id != "SoundlyFixture":
            raise ImportErrorDetail("fixture_only", "This server resolves only the synthetic test Reel.")
        job.creator = "Soundly"
        job.caption = "Soundly synthetic Reel"
        job.state = "Downloading"
        await asyncio.to_thread(shutil.copyfile, ROOT / "fixtures" / "tone.mp4", source)


class YtDlpResolver:
    def __init__(self):
        self.binary = shutil.which("yt-dlp")
        if not self.binary:
            raise RuntimeError("Install yt-dlp on the backend PATH.")
        configured = {value.strip() for value in os.getenv("AUTHORIZED_REELS", "").split(",")}
        self.allow_all = "*" in configured
        self.allowed = set(filter(CODE.fullmatch, configured))

    async def retrieve(self, job, source, *, format_selector="bestaudio/best"):
        if not self.allow_all and job.reel_id not in self.allowed:
            raise ImportErrorDetail("reel_not_authorized", "This Reel has not been approved for this server.", 403)
        job.state = "Downloading"
        log_path = source.with_name(source.name + ".yt-dlp.log")
        metadata_path = source.with_name(source.name + ".metadata")
        output_base = source.with_suffix("")
        media_extensions = {".aac", ".flac", ".m4a", ".mkv", ".mp3", ".mp4", ".ogg", ".wav", ".webm"}
        media_files = []
        selected_format = None
        try:
            routes = [job.route, "reel"] if job.route == "p" else [job.route]
            last_detail, last_exit = "", 0
            for route in routes:
                for path in source.parent.glob(source.stem + ".*"):
                    if path.suffix.lower() in media_extensions:
                        path.unlink(missing_ok=True)
                with log_path.open("wb") as log_file:
                    with metadata_path.open("wb") as metadata_file:
                        process = await asyncio.create_subprocess_exec(
                            self.binary, "--ignore-config", "--no-plugin-dirs", "--no-playlist",
                            "--use-extractors", "Instagram", "--socket-timeout", "12",
                            "--retries", "0", "--extractor-retries", "0", "--no-part", "--no-progress",
                            "--no-simulate", "--impersonate", "chrome",
                            "--max-filesize", str(MAX_BYTES), "--match-filter", "!is_live & !has_drm",
                            "--print", "title:%(title)s", "--print", "creator:%(uploader)s",
                            "--print", "track:%(track)s", "--print", "artist:%(artist)s",
                            "--print", "format:%(format_id)s",
                            "-f", format_selector,
                            "-o", str(output_base.resolve()) + ".%(ext)s", "--",
                            f"https://www.instagram.com/{route}/{job.reel_id}/",
                            stdout=metadata_file, stderr=log_file,
                        )
                        try:
                            while process.returncode is None:
                                media_files = [path for path in source.parent.glob(source.stem + ".*")
                                               if path.suffix.lower() in media_extensions]
                                if any(path.stat().st_size > MAX_BYTES for path in media_files):
                                    raise ImportErrorDetail("media_too_large", "This post exceeds the media size limit.")
                                await asyncio.sleep(0.15)
                        finally:
                            if process.returncode is None:
                                process.kill()
                                await process.wait()
                metadata = {}
                for line in metadata_path.read_text(encoding="utf-8", errors="replace").splitlines():
                    key, separator, value = line.partition(":")
                    value = value.strip()
                    if separator and value and value.lower() not in {"na", "none"}:
                        metadata[key] = value
                job.caption = metadata.get("title") or job.caption
                job.creator = metadata.get("creator") or job.creator
                job.audio_title = metadata.get("track") or job.audio_title
                job.artist = metadata.get("artist") or job.artist
                media_files = [path for path in source.parent.glob(source.stem + ".*")
                               if path.suffix.lower() in media_extensions]
                if process.returncode == 0 and media_files:
                    max(media_files, key=lambda path: path.stat().st_size).replace(source)
                    selected_format = metadata.get("format")
                    break
                with log_path.open("rb") as log_file:
                    log_file.seek(max(0, log_path.stat().st_size - 4096))
                    last_detail = log_file.read().decode("utf-8", errors="replace")
                last_exit = process.returncode
                if not (route == "p" and "there is no video in this post" in last_detail.lower()):
                    break
            if not source.is_file() or not 0 < source.stat().st_size <= MAX_BYTES:
                detail = re.sub(r"https?://\S+", "[url]", last_detail)
                logger.warning("yt-dlp could not resolve Reel %s (exit=%s): %s",
                               job.reel_id, last_exit, detail[-2000:].strip())
                if "there is no video in this post" in last_detail.lower():
                    raise ImportErrorDetail(
                        "video_unavailable",
                        "Instagram did not expose a video stream for this post, so Verya has no audio stream to extract.",
                    )
                raise ImportErrorDetail("media_unavailable", "Instagram did not provide a supported public audio stream.")
            return selected_format
        finally:
            for path in source.parent.glob(source.stem + ".*"):
                if path != source and path.suffix.lower() in media_extensions:
                    path.unlink(missing_ok=True)
            log_path.unlink(missing_ok=True)
            metadata_path.unlink(missing_ok=True)


class CobaltResolver:
    def __init__(self):
        self.base = os.environ["COBALT_URL"].rstrip("/")
        parsed = urlsplit(self.base)
        if parsed.scheme not in {"http", "https"} or not parsed.hostname or parsed.username or parsed.password or parsed.path:
            raise ValueError("COBALT_URL must be a dedicated trusted origin.")
        self.key = os.getenv("COBALT_API_KEY")
        configured = {value.strip() for value in os.getenv("AUTHORIZED_REELS", "").split(",")}
        self.allow_all = "*" in configured
        self.allowed = set(filter(CODE.fullmatch, configured))

    async def retrieve(self, job, source):
        if not self.allow_all and job.reel_id not in self.allowed:
            raise ImportErrorDetail("reel_not_authorized", "This Reel has not been approved for this server.", 403)
        headers = {"Accept": "application/json", "Accept-Encoding": "identity"}
        if self.key:
            headers["Authorization"] = "Api-Key " + self.key
        async with httpx.AsyncClient(timeout=15, follow_redirects=False, trust_env=False) as client:
            url = f"https://www.instagram.com/{job.route}/{job.reel_id}/"
            async with client.stream("POST", self.base + "/", headers=headers,
                                     json={"url": url, "downloadMode": "audio", "audioFormat": "mp3", "alwaysProxy": True}) as response:
                if response.status_code in {429, 502, 503, 504}:
                    raise ImportErrorDetail("provider_busy", "The Reel provider is temporarily unavailable.", 503, True)
                if response.status_code in {401, 403}:
                    raise ImportErrorDetail("provider_access", "The Reel provider rejected access.")
                if response.status_code != 200:
                    raise ImportErrorDetail("provider_rejected", "The provider could not resolve permitted audio.")
                body = bytearray()
                if response.headers.get("content-encoding", "identity").lower() != "identity":
                    raise ImportErrorDetail("provider_response", "The provider returned an unsupported encoding.")
                async for chunk in response.aiter_raw(chunk_size=65536):
                    body.extend(chunk)
                    if len(body) > 65536:
                        raise ImportErrorDetail("provider_response", "The provider returned an oversized response.")
            tunnel = parse_cobalt_response(self.base, json.loads(body))
            job.state = "Downloading"
            async with client.stream("GET", tunnel, headers={"Accept-Encoding": "identity"}) as stream:
                if stream.status_code != 200:
                    raise ImportErrorDetail("download_failed", "The resolved media download failed.", 503, True)
                if stream.headers.get("content-encoding", "identity").lower() != "identity":
                    raise ImportErrorDetail("provider_response", "The provider returned an unsupported encoding.")
                media_type = stream.headers.get("content-type", "").split(";")[0].strip().lower()
                if not (media_type.startswith(("audio/", "video/")) or media_type == "application/octet-stream"):
                    raise ImportErrorDetail("not_media", "The provider response did not contain audio or video.")
                total = 0
                with source.open("wb") as file:
                    async for chunk in stream.aiter_raw(chunk_size=65536):
                        total += len(chunk)
                        if total > MAX_BYTES:
                            raise ImportErrorDetail("media_too_large", "This Reel exceeds the media size limit.")
                        file.write(chunk)


def parse_cobalt_response(base, payload):
    if not isinstance(payload, dict) or payload.get("status") != "tunnel":
        raise ImportErrorDetail("provider_unsupported", "The provider did not return a single authorized audio stream.")
    return checked_tunnel(base, payload.get("url"))


async def extract_audio(source, output):
    with source.open("rb") as stream:
        magic = stream.read(16)
    if magic[4:8] == b"ftyp":
        demuxer, options = "mov", ["-enable_drefs", "0"]
    elif magic.startswith(bytes.fromhex("1a45dfa3")):
        demuxer, options = "matroska", []
    elif magic.startswith(b"OggS"):
        demuxer, options = "ogg", []
    elif magic.startswith(b"fLaC"):
        demuxer, options = "flac", []
    elif magic.startswith(b"RIFF") and magic[8:12] == b"WAVE":
        demuxer, options = "wav", []
    elif len(magic) >= 2 and magic[:2] == b"\xff\xf1":
        demuxer, options = "aac", []
    elif magic.startswith(b"ID3") or len(magic) >= 2 and magic[0] == 255 and magic[1] & 224 == 224:
        demuxer, options = "mp3", []
    else:
        raise ImportErrorDetail("invalid_media", "The provider returned an unsupported audio format.")
    process = await asyncio.create_subprocess_exec(
        os.getenv("FFMPEG", "ffmpeg"), "-nostdin", "-loglevel", "error", "-protocol_whitelist", "file",
        "-f", demuxer, *options, "-i", str(source),
        "-map", "0:a:0", "-vn", "-map_metadata", "-1", "-ac", "2",
        "-ar", "44100", "-c:a", "aac", "-b:a", "128k",
        "-fs", str(MAX_BYTES + 1), "-movflags", "+faststart", str(output),
        stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.PIPE,
    )
    try:
        _, stderr = await asyncio.wait_for(process.communicate(), 45)
    finally:
        if process.returncode is None:
            process.kill()
            await process.wait()
    exit_code = process.returncode
    if exit_code or not output.is_file() or output.stat().st_size < 100:
        detail = stderr.decode("utf-8", errors="replace")
        detail = re.sub(r"https?://\S+", "[url]", detail)
        logger.warning("FFmpeg audio extraction failed (exit=%s, input=%s, bytes=%s): %s",
                       exit_code, demuxer, source.stat().st_size, detail[-2000:].strip())
        if "matches no streams" in detail or "matches no stream" in detail:
            raise ImportErrorDetail(
                "no_audio_track",
                "Instagram returned this Reel without a usable audio track. Try again later or use a Reel with audible sound.",
            )
        raise ImportErrorDetail("invalid_audio", "The media did not contain playable audio.")
    if output.stat().st_size > MAX_BYTES:
        raise ImportErrorDetail("media_too_large", "The full audio exceeds the media size limit.")
    try:
        probe = await asyncio.create_subprocess_exec(
            os.getenv("FFPROBE", "ffprobe"), "-v", "error", "-f", "mov",
            "-show_entries", "format=duration", "-of", "csv=p=0", str(output),
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL,
        )
    except FileNotFoundError:
        return None
    try:
        metadata, _ = await asyncio.wait_for(probe.communicate(), 8)
    finally:
        if probe.returncode is None:
            probe.kill()
            await probe.wait()
    try:
        return round(float(metadata) * 1000) if probe.returncode == 0 else None
    except (ValueError, OverflowError):
        return None


class ImportBody(BaseModel):
    url: str = Field(max_length=2048)


async def read_import_body(request: Request) -> ImportBody:
    body = bytearray()
    async for chunk in request.stream():
        if len(chunk) > MAX_IMPORT_BODY - len(body):
            raise ImportErrorDetail("request_too_large", "The import request is too large.", 413)
        body.extend(chunk)
    try:
        return ImportBody.model_validate_json(body)
    except ValidationError:
        raise ImportErrorDetail("invalid_request", "Provide a JSON object with a Reel URL.") from None


def create_app(resolver=None, token=None, spool=None, public_imports=None):
    if public_imports is None:
        configured_public_imports = os.getenv("VERYA_PUBLIC_IMPORTS")
        if configured_public_imports is None:
            public_imports = (
                os.getenv("RENDER_EXTERNAL_HOSTNAME") == "soundly-reel-api.onrender.com"
                and os.getenv("IS_PULL_REQUEST") != "true"
            )
        else:
            public_imports = configured_public_imports == "1"
    token = token or os.getenv("SOUNDLY_TOKEN", "")
    spool = Path(spool or os.getenv("SOUNDLY_SPOOL", str(ROOT / ".spool")))
    jobs = {}
    public_jobs = set()
    by_reel = {}
    requests = deque()
    public_submissions = deque()
    workers = set()
    slots = asyncio.Semaphore(2)

    def authenticate(authorization: str = Header(default="")):
        if len(token) < 32 or not hmac.compare_digest(authorization.encode(), ("Bearer " + token).encode()):
            raise ImportErrorDetail("unauthorized", "Configure the Verya server access token.", 401)

    def allow_public():
        if not public_imports:
            raise ImportErrorDetail("public_import_unavailable", "Public Reel imports are unavailable.", 503, True)

    def expire():
        now = time.time()
        for job in list(jobs.values()):
            if job.finished_at and job.finished_at + TTL < now:
                jobs.pop(job.id)
                reel_key = (job.id in public_jobs, job.route, job.reel_id)
                public_jobs.discard(job.id)
                if by_reel.get(reel_key) == job.id:
                    by_reel.pop(reel_key)
                (spool / (job.id + ".m4a")).unlink(missing_ok=True)

    async def process(job):
        source = spool / (job.id + ".source")
        output = spool / (job.id + ".m4a")
        try:
            async with slots:
                job.state = "Resolving"
                resolver = app.state.resolver
                selected_format = await asyncio.wait_for(resolver.retrieve(job, source), 60)
                job.state = "Processing"
                try:
                    job.duration = await extract_audio(source, output)
                except ImportErrorDetail as error:
                    if error.code != "no_audio_track" or not isinstance(resolver, YtDlpResolver):
                        raise
                    tried_formats = set()
                    for _ in range(2):
                        if selected_format and re.fullmatch(r"[a-zA-Z0-9_-]{1,80}", selected_format):
                            tried_formats.add(selected_format)
                        filters = "[ext=mp4][protocol=https]" + "".join(
                            f"[format_id!={value}]" for value in sorted(tried_formats)
                        )
                        source.unlink(missing_ok=True)
                        output.unlink(missing_ok=True)
                        try:
                            selected_format = await asyncio.wait_for(resolver.retrieve(
                                job, source, format_selector=f"best{filters}/best*[vcodec!=none]{filters}"
                            ), 18)
                        except ImportErrorDetail as alternate_error:
                            if alternate_error.code == "media_unavailable":
                                raise error from alternate_error
                            raise
                        job.state = "Processing"
                        try:
                            job.duration = await extract_audio(source, output)
                            break
                        except ImportErrorDetail as alternate_error:
                            if alternate_error.code != "no_audio_track":
                                raise
                    else:
                        raise
                job.size = output.stat().st_size
                job.state = "Completed"
        except (TimeoutError, httpx.TransportError):
            job.error = {"code": "timed_out", "message": "The provider or processor timed out.", "retryable": True}
        except ImportErrorDetail as exc:
            job.error = {"code": exc.code, "message": exc.message, "retryable": exc.retryable}
        except (OSError, ValueError):
            job.error = {"code": "processing_error", "message": "The server could not process the media.", "retryable": False}
        finally:
            if job.state != "Completed":
                if job.error is None:
                    job.error = {"code": "processing_error", "message": "The server could not process the media.",
                                 "retryable": True}
                job.state = "Failed"
            job.finished_at = time.time()
            source.unlink(missing_ok=True)
            if job.state == "Failed":
                output.unlink(missing_ok=True)

    @asynccontextmanager
    async def lifespan(app):
        if len(token) < 32:
            raise RuntimeError("Use setup.bat or set a random SOUNDLY_TOKEN of at least 32 characters.")
        provider = os.getenv("RESOLVER", "fixture")
        if resolver is not None:
            app.state.resolver = resolver
        elif provider == "fixture":
            app.state.resolver = FixtureResolver()
        elif provider == "yt-dlp":
            app.state.resolver = YtDlpResolver()
        elif provider == "cobalt":
            app.state.resolver = CobaltResolver()
        else:
            raise RuntimeError("Unknown resolver provider.")
        spool.mkdir(parents=True, exist_ok=True)
        for path in spool.iterdir():
            if re.fullmatch(r"[a-f0-9]{32}\.(m4a|source)", path.name):
                path.unlink()
        async def clean():
            while True:
                await asyncio.sleep(30)
                expire()
        cleanup = asyncio.create_task(clean())
        yield
        tasks = [cleanup, *workers]
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)

    app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    @app.exception_handler(ImportErrorDetail)
    async def error_handler(request, exc):
        return JSONResponse({"error": {"code": exc.code, "message": exc.message, "retryable": exc.retryable}},
                            status_code=exc.status)

    @app.get("/health")
    async def health():
        return {"status": "ok"}

    @app.head("/health")
    async def health_head():
        return Response(status_code=200)

    @app.post("/api/v1/imports", status_code=202, dependencies=[Depends(authenticate)])
    @app.post("/api/v1/public/imports", status_code=202, dependencies=[Depends(allow_public)])
    async def submit(request: Request):
        public = request.scope["route"].path.startswith("/api/v1/public/")
        body = await read_import_body(request)
        route, code = reel_parts(body.url) or (None, None)
        if route is None:
            raise ImportErrorDetail("invalid_reel", "Share an Instagram video permalink.")
        expire()
        now = time.monotonic()
        while requests and now - requests[0] > 86400:
            requests.popleft()
        if len(requests) >= MAX_IMPORTS_PER_DAY:
            raise ImportErrorDetail("rate_limit", "Too many imports. Try again shortly.", 429, True)
        if sum(now - submitted < 3600 for submitted in requests) >= MAX_IMPORTS_PER_HOUR:
            raise ImportErrorDetail("rate_limit", "The server has reached its hourly import limit.", 429, True)
        reel_key = (public, route, code)
        if reel_key in by_reel:
            existing = jobs[by_reel[reel_key]]
            if existing.state != "Failed" or (
                not existing.error["retryable"] and existing.error["code"] != "no_audio_track"
            ):
                return {"jobId": existing.id}
        if public:
            client = request.client.host if request.client else ""
            while public_submissions and now - public_submissions[0][0] >= 3600:
                public_submissions.popleft()
            if sum(host == client for _, host in public_submissions) >= 3:
                raise ImportErrorDetail("rate_limit", "You have reached the hourly Reel import limit. Try again later.", 429, True)
        if len(workers) >= 8 or len(jobs) >= 100:
            raise ImportErrorDetail("capacity", "The import queue is full. Try again shortly.", 503, True)
        job = Job(uuid4().hex, code, route)
        requests.append(now)
        jobs[job.id] = job
        if public:
            public_submissions.append((now, client))
            public_jobs.add(job.id)
        by_reel[reel_key] = job.id
        task = asyncio.create_task(process(job))
        workers.add(task)
        task.add_done_callback(workers.discard)
        return {"jobId": job.id}

    def get_job(job_id, public):
        expire()
        if job_id not in jobs or (job_id in public_jobs) != public:
            raise ImportErrorDetail("unknown_job", "This import expired. Retry the Reel.", 404, True)
        return jobs[job_id]

    @app.get("/api/v1/imports/{job_id}", dependencies=[Depends(authenticate)])
    @app.get("/api/v1/public/imports/{job_id}", dependencies=[Depends(allow_public)])
    async def status(job_id: str, request: Request, response: Response):
        response.headers["Cache-Control"] = "no-store"
        public = request.scope["route"].path.startswith("/api/v1/public/")
        job = get_job(job_id, public)
        prefix = "/api/v1/public/imports" if public else "/api/v1/imports"
        completed = job.state == "Completed"
        return {"jobId": job.id, "state": job.state, "reelId": job.reel_id, "creator": job.creator,
                "caption": job.caption, "audioTitle": job.audio_title, "artist": job.artist, "duration": job.duration,
                "fileSize": job.size, "mimeType": "audio/mp4" if completed else None,
                "downloadUrl": f"{prefix}/{job.id}/media" if completed else None, "error": job.error}

    @app.get("/api/v1/imports/{job_id}/media", dependencies=[Depends(authenticate)])
    @app.get("/api/v1/public/imports/{job_id}/media", dependencies=[Depends(allow_public)])
    async def download(job_id: str, request: Request):
        job = get_job(job_id, request.scope["route"].path.startswith("/api/v1/public/"))
        if job.state != "Completed":
            raise ImportErrorDetail("not_ready", "The audio is not ready.", 409)
        return FileResponse(spool / (job.id + ".m4a"), media_type="audio/mp4",
                            headers={"Cache-Control": "no-store"})

    return app


app = create_app()

