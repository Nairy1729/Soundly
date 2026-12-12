# Soundly Reel import server

## Windows

From this directory, run `setup.bat` to install the Python dependencies into a local virtual environment and generate a Soundly access token in `.env`. Python 3.11 or newer and FFmpeg on PATH are required. Start with `start-backend.bat`, check with `curl.exe http://127.0.0.1:8787/health`, and stop with `stop-backend.bat`.

The default provider is a synthetic fixture at `https://www.instagram.com/reel/SoundlyFixture/`. The fixture is local and this test sends no request to Instagram. In the emulator, set the debug app’s **Import settings** backend URL to `http://10.0.2.2:8787`. For a USB-connected phone, use `adb -s PHONE_SERIAL reverse tcp:8787 tcp:8787` and set the URL to `http://127.0.0.1:8787`. Set the **Soundly server access token** from your local `.env`. This token is distinct from any provider credential. Keep both out of chat, screenshots, and source control.

For trusted LAN testing, terminate HTTPS at a local proxy with a certificate trusted by Android and forward privately to port 8787. The debug build allows HTTP only for the emulator host alias and USB loopback. The customer build uses the Verya-hosted public Reel endpoint and has no server credential settings. Keep one Soundly server process per spool and use a dedicated private Cobalt instance. Docker Compose builds Soundly with FFmpeg and publishes its service only to laptop loopback. Supply the generated `.env` before starting Compose.

## Authorized Cobalt imports

Run a maintained Cobalt instance using its own deployment guide. Set `RESOLVER=cobalt`, `COBALT_URL` to the dedicated instance’s origin, and `COBALT_API_KEY` if it uses API key authentication. Set `AUTHORIZED_REELS` to a comma-separated list of approved, public Reel shortcodes. Restart Soundly’s backend. Keep Cobalt and its credentials private. Soundly accepts a single Cobalt media tunnel on that configured origin and checks and converts the downloaded media with FFmpeg. Feed posts, login-required media, private Reels, short share redirect URLs, pickers, and direct CDN responses are rejected.

For a deployment outside the laptop, run the containers behind an HTTPS reverse proxy, apply request body and connection limits there, isolate the Cobalt server’s egress from private infrastructure, and keep its credentials in the server environment. The current backend is intended for a trusted single owner or test group. Jobs and deduplication are kept in memory, stored media expires after 30 minutes, and a process restart clears the spool. Android retries by resubmitting the same canonical Reel when necessary.

## API

- `POST /api/v1/imports` with `{"url":"https://www.instagram.com/reel/CODE/"}` returns `jobId` with HTTP 202.
- `GET /api/v1/imports/{jobId}` returns job state, metadata, and a relative download URL when done. Unavailable metadata is null.
- `GET /api/v1/imports/{jobId}/media` returns temporary, validated AAC audio in an M4A container.
- The three import routes require `Authorization: Bearer <Soundly server token>`. `GET /health` is unauthenticated.

## Tests

```powershell
.\.venv\Scripts\python.exe -m unittest -v test_backend
```

Android’s ReelPipelineTest can be run with instrumentation arguments `fixtureBackend` and `fixtureToken` against the running fixture server.


## Public Verya imports

The production service at `soundly-reel-api.onrender.com` enables `/api/v1/public/imports` and its status and media routes by default. Preview and staging services can opt in with `VERYA_PUBLIC_IMPORTS=1`. Set `VERYA_PUBLIC_IMPORTS=0` to disable public imports. The existing authenticated routes continue to use the operator token. Public imports use the configured provider allowlist and share the server admission and concurrency limits. Each client IP can start up to three new public jobs per hour. Job IDs grant read access to their corresponding public jobs until expiry.
