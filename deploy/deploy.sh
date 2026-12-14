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
    --exclude=docs/ --exclude=install.sh --exclude=docker-compose.yml \
    ./ unraid:/mnt/user/appdata/sketcher-web/html/
rsync -a deploy/docker-compose.yml deploy/nginx.conf unraid:/mnt/user/appdata/sketcher-web/
rsync -a server/Dockerfile server/requirements.txt server/app.py server/auth.py \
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
# Sessions are signed with this secret (a new one logs everyone out).
if ! grep -q '^SKETCHER_SECRET=' .env; then
    python3 -c 'import secrets; print("SKETCHER_SECRET=" + secrets.token_urlsafe(48))' >> .env
fi
# The picture service reads ComfyUI's address from the environment.
if ! grep -q '^COMFYUI_URL=' .env; then
    echo 'COMFYUI_URL=http://192.168.2.2:8190' >> .env
fi
chmod 600 .env
cd /mnt/user/appdata/sketcher-web
# cloudflared runs on Unraid's default Docker bridge (dynamic address), and
# calls to the published port can also arrive from the sketcher-web network's
# gateway: nginx trusts CF-Connecting-IP only from these.
cat > trusted-proxies.conf <<'TRUST'
172.17.0.0/16 1;
192.168.16.1 1;
TRUST
docker compose up -d --build --force-recreate sketcher-imagine sketcher-web
curl --retry 30 --retry-all-errors --retry-delay 1 -fsS -o /dev/null http://localhost:8420/login
echo
# Everything sits behind the PIN: without a session the page redirects to
# the login page and files give 401. The login page itself must load.
curl -fsS -o /dev/null http://localhost:8420/login
echo "OK /login"
for page in / /src/app.js /api/health; do
    code=$(curl -s -o /dev/null -w '%{http_code}' -H 'Accept: text/html' "http://localhost:8420$page")
    case "$code" in
        302|401) echo "OK $page is behind the PIN ($code)" ;;
        *) echo "FAIL $page answered $code without a session" >&2; exit 1 ;;
    esac
done
REMOTE
