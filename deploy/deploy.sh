#!/bin/sh
set -eu
# Always ship the committed main branch, whichever checkout runs this, so a
# feature worktree can never roll the live site back.
repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
build=$(mktemp -d)
trap 'rm -rf "$build"' EXIT
# mktemp makes a 0700 folder; rsync -a would copy that mode onto html/.
chmod 755 "$build"
git -C "$repo" archive main | tar -x -C "$build"
cd "$build"
echo "Deploying main at $(git -C "$repo" rev-parse --short main)"

ssh unraid 'mkdir -p /mnt/user/appdata/sketcher-web/html /mnt/user/appdata/sketcher-imagine/server /mnt/user/appdata/sketcher-imagine/models && chown 65534:65534 /mnt/user/appdata/sketcher-imagine/models'
rsync -a --delete --exclude='.*' --exclude='*.md' --exclude=package.json \
    --exclude=node_modules/ --exclude=test/ --exclude=e2e/ --exclude=reference/ \
    --exclude=tools/ --exclude=server/ --exclude=deploy/ \
    ./ unraid:/mnt/user/appdata/sketcher-web/html/
rsync -a deploy/docker-compose.yml deploy/nginx.conf unraid:/mnt/user/appdata/sketcher-web/
rsync -a server/Dockerfile server/requirements.txt server/app.py \
    server/pictures.py server/safety.py server/speech.py server/workflow.json unraid:/mnt/user/appdata/sketcher-imagine/server/

ssh unraid 'sh -se' <<'REMOTE'
cd /mnt/user/appdata/sketcher-imagine
if [ ! -e .env ]; then
    (umask 077 && python3 - <<'PY'
import secrets
with open(".env", "x") as file:
    print(f"SKETCHER_PIN={secrets.randbelow(10000):04d}", file=file)
PY
    )
fi
chmod 600 .env
cd /mnt/user/appdata/sketcher-web
docker compose up -d --build --force-recreate sketcher-imagine sketcher-web
curl --retry 30 --retry-all-errors --retry-delay 1 -fsS http://localhost:8420/api/health
echo
# The static site must be readable too (a 0700 html folder gives 403).
for page in / /src/app.js; do
    curl -fsS -o /dev/null "http://localhost:8420$page"
    echo "OK $page"
done
REMOTE
