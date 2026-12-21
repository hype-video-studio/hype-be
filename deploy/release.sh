#!/usr/bin/env bash
set -euo pipefail

deploy_request=${SSH_ORIGINAL_COMMAND:-}
keys=()
provider_keys=()
case "$deploy_request" in
  db-env-v1:*|app-env-v2:*|app-env-v3:*|studio-env-v3:*|studio-env-v4:*)
    keys=(SPRING_DATASOURCE_URL SPRING_DATASOURCE_USERNAME SPRING_DATASOURCE_PASSWORD)
    if [[ $deploy_request != db-env-v1:* ]]; then
      keys+=(GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET)
    fi
    if [[ $deploy_request == app-env-v3:* ]]; then
      keys+=(OPENAI_API_KEY)
    elif [[ $deploy_request == studio-env-v3:* || $deploy_request == studio-env-v4:* ]]; then
      provider_keys=(OPENAI_API_KEY DATA_GO_KR_SERVICE_KEY ACESTEP_API_URL ACESTEP_API_KEY HF_TOKEN
        STUDIO_MEDIA_PROVIDER AGNES_API_KEY AGNES_FREE_TRIAL_CONFIRMED)
      if [[ $deploy_request == studio-env-v4:* ]]; then provider_keys+=(GEMINI_API_KEY); fi
    fi
    revision=${deploy_request#*:}
    ;;
  *) revision=$deploy_request ;;
esac
if [[ ! $revision =~ ^[a-f0-9]{40}$ ]]; then
  echo 'Expected a Git commit SHA' >&2
  exit 1
fi

for key in "${keys[@]}"; do
  IFS= read -r encoded
  value=$(printf '%s' "$encoded" | base64 -d)
  if [[ -z $value ]]; then
    printf 'Missing value for %s\n' "$key" >&2
    exit 1
  fi
  export "$key=$value"
done
for key in "${provider_keys[@]}"; do
  IFS= read -r encoded
  value=$(printf '%s' "$encoded" | base64 -d)
  if [[ -n $value ]]; then
    export "$key=$value"
  fi
done

cd /opt/hype-be
exec 9<>.release.lock
flock 9
export HYPE_BE_IMAGE="hype-be:$revision"

container=$(docker compose ps -aq hype-be)
previous_image=''
if [[ -n $container ]]; then
  previous_image=$(docker inspect --format '{{.Config.Image}}' "$container")
fi

docker load --quiet
docker image inspect "$HYPE_BE_IMAGE" >/dev/null

if ! docker compose up -d --no-deps --pull never --wait --wait-timeout 60 hype-be; then
  docker compose logs --tail 60 hype-be >&2 || true
  if [[ -n $previous_image ]]; then
    HYPE_BE_IMAGE="$previous_image" docker compose up -d --no-deps --pull never --wait --wait-timeout 60 hype-be
  fi
  exit 1
fi

while read -r tag; do
  image="hype-be:$tag"
  if [[ $tag =~ ^[a-f0-9]{40}$ && $image != "$HYPE_BE_IMAGE" && $image != "$previous_image" ]]; then
    docker image rm "$image" >/dev/null || true
  fi
done < <(docker image ls hype-be --format '{{.Tag}}')
