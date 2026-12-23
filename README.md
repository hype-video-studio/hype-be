# Hype backend

The studio stores scripts, source photos and generation state in the existing owner-scoped Flow. The renderer saves photos and videos under build/studio-media. The Compose service mounts that directory on a persistent volume.

Reference uploads accept JPEG and PNG files up to 12 MB. The editor serves them to the project owner. Agnes can fetch a reference through a four-hour link bound to that image and project. Keep the media volume mounted to preserve the signing key and reference files.

Production serves those links from `https://api.hype.trendswhat.com`. A local Agnes instance needs a public HTTPS address for its own backend, configured through `studio.references.public-origin`. Without one, the editor can still prepare and preview the images. Providers that upload media directly can render them without a public address.

## Source layout

The [application packages](src/main/java/com/trendswhat/hypebe) group code by domain. Tests mirror those packages under `src/test/java`.

| Package | Responsibility |
| --- | --- |
| `auth` | Guest and OIDC accounts, profile access and security configuration |
| `flow` | Planning conversations, travel ideas, destinations and recent work |
| `project` | Local imports, project copies and trash |
| `studio` | Scripts, photos, soundtracks, video versions and media processing |
| `editor` | Imported tracks, timeline edits, previews and exports |
| `generation` | Device models, camera effects, Wan and external video jobs |
| `production` | Conversational production, approvals and background stages |

Each domain has five packages. A `controller` reads the HTTP request and calls a `service` to coordinate the operation. A `repository` handles persistence. The `domain` package holds models and business rules, and `dto` defines the data exchanged with clients.

Shared HTTP responses and error mapping live in `common/web`. [ArchitectureTest](src/test/java/com/trendswhat/hypebe/ArchitectureTest.java) checks layer dependencies and JDBC access as part of `./gradlew test`.

## Studio code map

- The script, photo, soundtrack and video controllers handle requests under `/api/flows/{id}/studio`. `StudioQueries` resolves versions and builds the view and generation quote. `Studio.Job` decides whether an edit requires photo work.
- `StudioFiles` owns project paths and storage. `ReferenceImages` handles image conversion and `MediaProcess` runs and validates media commands. `StudioAssembler` combines generated clips.
- The editor imports media through `EditorVisuals` and `EditorAudioTracks`. `EditorFrames` reads frames and scene changes. `EditorPictureRenderer` composes the timeline and `EditorExport` mixes audio and binds captions.
- Move one or more projects with `POST /api/flows/trash/move` and an `ids` array. `ProjectTrash` checks ownership and active work for the entire selection in one transaction.

## Conversational production

The non-local flow uses the existing `OPENAI_API_KEY` for directing two 15-second cuts and optional references. Set `GEMINI_API_KEY` on the backend for [Gemini Omni](https://aistudio.google.com/docs/omni) and [Lyria 4](https://aistudio.google.com/docs/music-generation). Both calls use the paid Gemini project. The legacy providers below serve earlier studio projects.

V25 adds the production snapshot. V26 adds the queue timestamp and index. The client gets a session CSRF token and the current revision from `GET /api/flows/{id}/studio/production`. Every command after start requires the current revision and selected idea ID. An explicit approval queues two 360p submissions. Service-hosted file delivery requires Google interaction storage. Each ticket is checkpointed before download. An expired paid submission requires manual confirmation before another charge. V29 limits non-admin users (including guests) to one completed video per calendar day in Asia/Seoul. GET /api/flows/video-quota returns the current user's usage and pending job. A reservation prevents concurrent generation and is released on failure. Completion and usage are committed together. Planning, drafts, editing and exports have no daily allowance.

The project folder contains the raw shots, an optional full-length music track, the 30-second master with original sound and a combined preview when music is selected. The editor uses the master and the independent music clip. It can adjust or remove the score without losing dialogue.

### Editing an existing production

The original production command sequence is unchanged. The editor reads the current master, timing and audio arrangement. Suggestions never start a production job. Project changes still use the existing timeline and audio endpoints with their own revision checks.

- `GET /api/flows/{id}/studio/timeline/filmstrip` returns a JPEG sampled once per second, in source order. It shares owner and version checks and the FFmpeg extraction slot with individual frames. The server caches the file by source identity, size and modification time. The browser can display the individual stills while waiting.
- Ordinary edits are interpreted by the client. `GET /api/flows/{id}/studio/edit-assistant` returns availability and a session CSRF token. It makes no model request. The owner must have a completed production.
- An optional `POST` to that endpoint requires `X-CSRF-TOKEN`, a UUID `requestId`, `confirmed: true` and a validated `input`. It uses the existing server-side OpenAI configuration. The client asks for permission on each request. The projection includes the user’s text, frame, cut titles and boundaries, music levels and ranges, caption and sound state. The assistant returns either a short question or up to eight bounded edit proposals for client review. It has no access to file selection, saving or exporting.
- The editor records the owner and request ID. Reusing an ID is rejected. A timeout can still be billable, so the service does not retry automatically. A disabled provider returns `503`. Client-side editing remains available.
- The source remains a 30 second master at 24 fps. A saved edit can use a subset of the original frames, play clips at 0.25–4× speed and contain up to 2,880 output frames. The audio arrangement, captions, markers, previews and exports use the edited clock. The original master stays available.
- `GET /api/flows/{id}/studio/edit-tools` issues a CSRF token for an authenticated owner of a completed project. The `translate` and `narrate` POST routes accept timed lines. They run on the server and share the transcode slots. Translation supports Korean, English, Japanese and Chinese, with English as an intermediate language. Narration supports Korean, English and Japanese. The client adds the preview WAV to the media library only on approval.
- The Docker build installs the Python runtime and verified model files under `/opt/hype-editor`. For development outside Docker, run `python3 tools/editor/prepare.py` with Python 3.11+ and venv support from the repository root under the backend service account. Allow about 1 GB for models plus the Python packages and temporary downloads. Start the backend in this directory. The editor workers operate offline and need no browser installation or API key. Face mosaic runs on the requested source frames during rendering. Check the result before sharing, especially for tiny or partly hidden faces.
- `./gradlew test --tests '*EditAssistantTest' --tests '*EditorFramesTest' --tests '*EditorToolsTest'` exercises validation, permissions, frame mapping, typed responses, failure behavior and filmstrip caching. The external model is mocked. The image sampling test runs when FFmpeg is installed.

## Local setup

- Use Java 25, MySQL, FFmpeg with libx264 and drawtext, ffprobe, Fontconfig and a Korean font such as Noto Sans CJK KR.
- Copy .env.example to .env.local and configure the database and Google OAuth.
- Set `OPENAI_API_KEY` to enable script generation through Spring AI. The default script model is `gpt-6.1-terra`. After checking licensed sources, the studio uses `gpt-image-2.6-flare` for missing references. It labels the result as AI-generated and reuses it when the same cut's inputs are prepared again. OpenAI API charges may apply.
- Start the [official ACE-Step 1.5 REST server](https://ace-step.github.io/ACE-Step-1.5/en/API) and set ACESTEP_API_URL. For a local server its default port is 8001. Set ACESTEP_API_KEY if the server requires it. The studio can render silent or uploaded-MP3 videos without ACE-Step.
- For Windows with an NVIDIA GPU, use the native [ACE-Step renderer setup](#music-generation-on-windows). A CPU installation can still run [acestep.cpp](https://github.com/ServeurpersoCom/acestep.cpp) on localhost port 18137 and use `python3 tools/ace_cpp_compat.py` on port 8001.
- Agnes Video 2.5 Flash is the default legacy video provider. Set AGNES_API_KEY and enable AGNES_FREE_TRIAL_CONFIRMED after verifying the account's zero-cost Default access. Each request accepts up to five reference images and lasts 4–12 seconds.
- To use BytePlus ModelArk locally, set `STUDIO_MEDIA_PROVIDER=byteplus` and supply `ARK_API_KEY` through the environment or a private Spring Boot properties import. Set `ARK_FREE_ONLY_CONFIRMED=true` after confirming [Free Tokens Only mode](https://docs.byteplus.com/en/docs/modelark/free-tokens-only-mode) in the account. Seedance 1.0 Pro creates 2–12 second portrait clips from one reference image per request. The editor estimates video cost using [ModelArk online list pricing](https://docs.byteplus.com/en/docs/modelark/model-pricing?redirect=1) for 720p portrait output. Actual usage and credits depend on the account and the generation result.
- Set STUDIO_MEDIA_PROVIDER=hf-ltx to select the public LTX Video Space. HF_TOKEN is optional. Its free ZeroGPU quota applies, and each request takes one reference shot and returns up to eight seconds.
- DATA_GO_KR_SERVICE_KEY enables live TourAPI lookup. The existing tourism snapshot is available without it, followed by Wikimedia search when official sources lack a reusable photo.
- Start the backend with ./gradlew bootRun and the frontend from the hype-fe repository.

## Music generation on Windows

Install Windows Python 3 with the `py.exe` launcher and the current NVIDIA driver. In a Windows folder, put the [acestep.cpp Windows build](https://github.com/ServeurpersoCom/acestep.cpp#windows) and its Vulkan DLLs in `bin`. Put these [GGUF weights](https://huggingface.co/Serveurperso/ACE-Step-1.5-GGUF/tree/main) in `models`:

- `acestep-5Hz-lm-0.6B-Q8_0.gguf`
- `Qwen3-Embedding-0.6B-Q8_0.gguf`
- `acestep-v15-turbo-Q4_K_M.gguf`
- `vae-BF16.gguf`

Run the launcher in Windows PowerShell. Set `ACESTEP_API_KEY` in its process environment to require the same bearer token from the backend. Keep the value in local configuration.

```powershell
.\tools\start_ace_windows.ps1 -InstallDirectory 'E:\AI-Video\hype-ace-windows'
```

The Windows API listens at `http://127.0.0.1:18001`. If the backend runs in WSL, start the relay from this repository in WSL with `python3 tools/ace_windows_relay.py`. It reaches Windows loopback through WSL interop and `curl.exe`. Keep `ACESTEP_API_URL=http://127.0.0.1:8001` in the WSL backend's local configuration. The separate ports avoid a conflict with WSL's automatic localhost forwarding, and both endpoints bind only to loopback.

The Windows launcher uses a single-item batch, a 2048-token context and tiled VAE decoding. New requests wait while free GPU memory is below 4,200 MiB. The bridge leaves the generation model on Windows and starts no CPU renderer in WSL. Silent and uploaded-MP3 projects can continue without the music service.

## Providers

ScriptGenerator, MediaGenerator and MusicGenerator keep the provider contracts independent. Spring registers adapters by ID. The properties studio.script.provider, studio.media.provider and studio.music.provider choose adapters for new work. Defaults are openai, agnes and ace-step. An earlier task uses its recorded provider even if the default changes. Keep that adapter and its credentials available until its tasks have finished.

New video plans keep independent cuts in separate requests and group consecutive cuts that continue the same motion with a shared reference photo. The planner joins or divides cuts when needed to fit the provider's duration and reference limits. The editor shows the affected cuts and the actual generation duration before a replacement. Existing renders remain available while a new version is being made.

Completed assets are put in the studio volume as soon as the provider returns a result. Retries read the existing task ID after a transient retrieval error. If the submit outcome is unknown, confirm the request was unaccepted in the provider's history before reopening submission. An accepted external request can outlive a project deletion.

## Travel photo selection

A storyboard can carry ordered lighting directions and per-cut overrides. For example, a day in Gyeongju can progress from morning through daylight and sunset to night. The writer receives the ordered labels. If the output loses a requested phase, the server repairs recognized lighting cues without repeating the writing request. A continuous shot can share a photo only when the location and lighting are compatible.

Local photo preparation first checks supplied photos and the bundled gallery. Missing shots use the public archive, licensed tourism records, TourAPI when configured, then Wikimedia Commons. Separate landmarks can search concurrently, up to three at a time. Lighting checks use the filename and a reduced image sample. They estimate visual compatibility and cannot certify the capture hour. If lookup fails, the editor offers recovery. A successful lookup with no suitable match can fall back to one or more billable OpenAI image requests. Automatic submissions use saved checkpoints. Reviewers can distinguish existing photos, uploads and generated images.

Under `/api/flows/{id}/studio` the editor uses the following operations.

| Request | Result |
| --- | --- |
| `GET /photos/{index}/choices?quick=true` | Returns the owner's local and cached choices, target light, configuration status, any existing alternative and a session-bound CSRF value. The response is marked `no-store`. |
| `GET /photos/{index}/choices` | Searches for eligible photos. Neither read invokes paid generation. |
| `POST /photos/{index}/generate` | An explicit request in the local editor. Send the CSRF header and saved script revision. The server derives location and approved visual attributes from the cut and checks ownership, editability and concurrent requests. An existing matching result is reused. |
| `PUT /photos/{index}/choices/{choiceId}` | Applies a reviewed candidate using the current script revision. The preceding request leaves the active shot intact. |

The two candidate lists exclude old text cards. Existing cards in saved work remain visible until explicitly replaced. The gallery's [72 source records](src/main/resources/studio/places/index.tsv) identify the place, Korea Tourism Organization identifier and original photo URL. Credit the Korea Tourism Organization (한국관광공사) under [공공누리 제1유형](https://www.kogl.or.kr/info/licenseType1.do). See the [Gyeongju footage and soundtrack credits](src/main/resources/studio/credits.txt) for the included sample.

For regression coverage, run `./gradlew test`. The security tests exercise authenticated reads, same-session generation, missing and foreign CSRF values, and ownership checks with a simulated provider. The search, lighting, script and billing tests use fixtures.

## Existing databases

The default Flyway location uses the dev V7–V9 migrations. Use it for a new database, a database that has reached V6, or a database that has applied that dev history.

Some studio builds applied a different V7–V9. If the history lists `create_flow_studio`, `add_flow_created_at` and `add_flow_deleted_at`, find the commit that supplied those migrations. Generate a location with `python3 tools/prepare_dev_migrations.py /path/to/new/migrations --ref <original-commit>` and set `--spring.flyway.locations=filesystem:/path/to/new/migrations` on a database copy. For example, `cc5b139` contains those studio versions. Flyway validates the original checksums while applying the current migrations. Regenerate the location with the same pinned commit when upgrading this database to a later release.

## Deployment

Install the updated `deploy/release.sh` and `deploy/compose.yml` on the deployment host before using the workflow's `studio-env-v4` request. Set the production provider keys and settings referenced by the workflow. To use BytePlus on the host, select `STUDIO_MEDIA_PROVIDER=byteplus` and provide the existing `ARK_API_KEY` and `ARK_FREE_ONLY_CONFIRMED` settings through the host's private Compose environment. Preserve the studio media volume across releases. The OCI deployment and the production secrets are administered separately from this repository.
