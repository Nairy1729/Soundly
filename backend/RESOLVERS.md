# Resolver evaluation

| Candidate | Findings | Soundly status |
| --- | --- | --- |
| Cobalt | The upstream API lists Instagram Reels and supports requesting audio through a tunnel. Self-hosted deployments use a dedicated API instance. The repository is AGPL-3.0 unless otherwise specified. Upstream reports show some Reel shapes can return an image or other unsuitable output. | Adapter implemented against the documented request shape. Real Instagram media remains unverified pending an authorized test Reel and a configured instance. |
| yt-dlp | The supported-sites list includes Instagram. The repository and Python wheels use the Unlicense, and some standalone binaries incorporate GPLv3+ dependencies. A Python deployment needs the tool and FFmpeg for conversion. Maintainers warn that extractors can break as upstream sites change. | Evaluated as an optional alternative. No adapter is enabled or shipped. |
| IGramAPI | The documented downloader consumes a media URL from an earlier lookup and requires an API key. It is a managed, credit-metered service and its URLs expire. | Evaluated only. No account, subscription, or dependency was added. |

- [Cobalt API contract](https://github.com/imputnet/cobalt/blob/main/docs/api.md)
- [Cobalt API deployment and support](https://github.com/imputnet/cobalt/blob/main/api/README.md)
- [Cobalt repository license](https://github.com/imputnet/cobalt)
- [yt-dlp installation and licensing](https://github.com/yt-dlp/yt-dlp)
- [yt-dlp supported sites](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md)
- [IGramAPI downloader](https://igramapi.com/docs/downloads/)

The fixture tests validate Soundly’s transport, worker, AAC output and local save pipeline. They do not exercise a live Instagram resolver. Docker CLI is installed on the development laptop, but its Linux engine was unavailable during verification, so the Cobalt container was not started.


Live verification succeeded with the yt-dlp adapter on shortcode DgSHQAfMHCh. The configured instance accepts approved shortcodes from AUTHORIZED_REELS.
