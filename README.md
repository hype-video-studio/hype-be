# Hype backend

The studio stores scripts, source photos and generation state in the existing owner-scoped Flow. The renderer saves photos and videos under build/studio-media. The Compose service mounts that directory on a persistent volume.

## Local setup

- Use Java 25, MySQL, FFmpeg with libx264 and drawtext, ffprobe, Fontconfig and a Korean font such as Noto Sans CJK KR.
- Copy .env.example to .env.local and configure the database and Google OAuth.
- Set OPENAI_API_KEY to enable script generation through Spring AI at https://api.openai.com/v1. The default script model is gpt-6.2-astra.
- Start the [official ACE-Step 1.5 REST server](https://ace-step.github.io/ACE-Step-1.5/en/API) and set ACESTEP_API_URL. For a local server its default port is 8001. Set ACESTEP_API_KEY if the server requires it. The studio can render silent or uploaded-MP3 videos without ACE-Step.
- To run quantized ACE-Step on a CPU, start [acestep.cpp](https://github.com/ServeurpersoCom/acestep.cpp) on localhost port 18137, then run `python3 tools/ace_cpp_compat.py`. The bridge listens on localhost port 8001 and works with the same ACESTEP_API_URL and ACESTEP_API_KEY settings.
- HF_TOKEN is an optional Hugging Face read token for the public LTX Video Space. Free ZeroGPU quota and availability apply. This provider accepts one reference shot per request and returns clips up to eight seconds long.
- Set STUDIO_MEDIA_PROVIDER=agnes to use Agnes Video 2.5 Flash with AGNES_API_KEY. Set AGNES_FREE_TRIAL_CONFIRMED=true after verifying the account's zero-cost Default access. The planner groups up to five reference shots into each 4–12 second request and minimizes requests for the 30-second timeline.
- DATA_GO_KR_SERVICE_KEY enables live TourAPI lookup. The existing tourism snapshot is available without it, followed by Wikimedia search when official sources lack a reusable photo.
- Start the backend with ./gradlew bootRun and the frontend from the hype-fe repository.

## Providers

ScriptGenerator, MediaGenerator and MusicGenerator keep the provider contracts independent. Spring registers adapters by ID. The properties studio.script.provider, studio.media.provider and studio.music.provider choose adapters for new work. Defaults are openai, hf-ltx and ace-step. An earlier task uses its recorded provider even if the default changes. Keep that adapter and its credentials available until its tasks have finished.

Completed assets are put in the studio volume as soon as the provider returns a result. Retries read the existing task ID after a transient retrieval error. If the submit outcome is unknown, confirm the request was unaccepted in the provider's history before reopening submission. An accepted external request can outlive a project deletion. Daily script requests are limited per owner.

## Existing dev databases

The default Flyway location uses the studio V7–V9. A database that already applied dev's V7–V9 must use those original migrations so their stored checksums validate. On a local database copy, generate that location with `python3 tools/prepare_dev_migrations.py /path/to/new/migrations --ref origin/dev`, then start with `--spring.flyway.locations=filesystem:/path/to/new/migrations`. Use the Git ref that matches the database. V10 and V11 add the studio schema and JDBC session tables where needed, and preserve existing project and session rows. Keep using the same location for later releases on that database lineage.

## Deployment

Install the updated `deploy/release.sh` and `deploy/compose.yml` on the deployment host before using the workflow's `studio-env-v3` request. Set the production provider keys and settings referenced by the workflow. Keep `AGNES_FREE_TRIAL_CONFIRMED` off until zero-cost eligibility has been verified for the account. Preserve the studio media volume across releases. The OCI deployment and the production secrets are administered separately from this repository.
