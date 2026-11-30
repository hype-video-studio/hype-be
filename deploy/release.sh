#!/usr/bin/env bash
set -euo pipefail

deploy_request=${SSH_ORIGINAL_COMMAND:-}
revision=${deploy_request#db-env-v1:}
if [[ ! $revision =~ ^[a-f0-9]{40}$ ]]; then
  echo 'Expected a Git commit SHA' >&2
  exit 1
fi

if [[ $deploy_request == db-env-v1:* ]]; then
  # Read the three secret lines before passing the remaining image stream to Docker.
  for key in SPRING_DATASOURCE_URL SPRING_DATASOURCE_USERNAME SPRING_DATASOURCE_PASSWORD; do
    IFS= read -r encoded
    value=$(printf '%s' "$encoded" | base64 -d)
    if [[ -z $value ]]; then
      printf 'Missing value for %s\n' "$key" >&2
      exit 1
    fi
    export "$key=$value"
  done
fi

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
