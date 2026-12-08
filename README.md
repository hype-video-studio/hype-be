# Hype backend

The studio stores scripts, source photos and generation state in the existing owner-scoped Flow. The renderer saves photos and videos under build/studio-media. The Compose service mounts that directory on a persistent volume.

## Local setup

- Use Java 25, MySQL, FFmpeg with libx264 and drawtext, ffprobe, and Noto Sans CJK KR.
- Copy .env.example to .env.local and configure the database and Google OAuth.
- Set OPENAI_API_KEY to enable script generation through Spring AI at https://api.openai.com/v1. The default script model is gpt-6.2-astra.
- Start the [official ACE-Step 1.5 REST server](https://ace-step.github.io/ACE-Step-1.5/en/API) and set ACESTEP_API_URL. For a local server its default port is 8001. Set ACESTEP_API_KEY if the server requires it. The studio can render silent or uploaded-MP3 videos without ACE-Step.
- To run quantized ACE-Step on a CPU, start [acestep.cpp](https://github.com/ServeurpersoCom/acestep.cpp) on localhost port 18137, then run `python3 tools/ace_cpp_compat.py`. The bridge listens on localhost port 8001 and works with the same ACESTEP_API_URL and ACESTEP_API_KEY settings.
- HF_TOKEN is an optional Hugging Face read token for the public LTX Video Space. Free ZeroGPU quota and availability apply. This provider accepts one reference shot per request and returns clips up to eight seconds long.
- Set STUDIO_MEDIA_PROVIDER=agnes to use Agnes Video 2.5 Flash with AGNES_API_KEY. Set AGNES_FREE_TRIAL_CONFIRMED=true after verifying the account's zero-cost Default access. The planner groups up to five reference shots into each 4–12 second request and minimizes requests for the 30-second timeline.
- DATA_GO_KR_SERVICE_KEY enables live TourAPI lookup. The existing tourism snapshot is available without it, followed by Wikimedia search when official sources lack a reusable photo.
- Start the backend with ./gradlew bootRun and the frontend from the hype-fe repository.

## Providers

ScriptGenerator, MediaGenerator and MusicGenerator keep the provider contracts independent. The active implementations are selected by studio.script.provider, studio.media.provider and studio.music.provider. Defaults are openai, hf-ltx and ace-step.

The existing OCI release workflow requires separate runtime configuration for the provider credentials and a persistent media directory when deploying the studio.
