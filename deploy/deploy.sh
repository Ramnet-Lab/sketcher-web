#!/bin/sh
set -eu
cd "$(dirname "$0")/.."

ssh unraid 'mkdir -p /mnt/user/appdata/sketcher-web/html /mnt/user/appdata/sketcher-imagine/server'
rsync -a --delete --exclude='.*' --exclude='*.md' --exclude=package.json \
    --exclude=node_modules/ --exclude=test/ --exclude=e2e/ --exclude=reference/ \
    --exclude=tools/ --exclude=server/ --exclude=deploy/ \
    ./ unraid:/mnt/user/appdata/sketcher-web/html/
rsync -a deploy/docker-compose.yml deploy/nginx.conf unraid:/mnt/user/appdata/sketcher-web/
rsync -a server/Dockerfile server/requirements.txt server/app.py server/pictures.py \
    server/safety.py server/workflow.json unraid:/mnt/user/appdata/sketcher-imagine/server/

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
curl --retry 10 --retry-connrefused --retry-delay 1 -fsS http://192.168.2.2:8420/api/health
echo
REMOTE
