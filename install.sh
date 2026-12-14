#!/bin/sh
# Sketcher Studio installer. Safe to run again: settings and secrets already
# in .env are kept unless you pass a new value. Run ./install.sh --help.
set -eu

usage() {
    cat <<'EOF'
Usage: ./install.sh [options]

Installs or updates Sketcher Studio with Docker Compose in this folder.

  --port N             Port for the web app (default 8420)
  --bind ADDR          Address to listen on (default 0.0.0.0, all)
  --pin DIGITS         PIN for the site, 4 to 12 digits (default: random)
  --comfyui MODE       Picture maker: bundled, external or none
                         bundled  run ComfyUI here (NVIDIA GPU, ~17 GB model)
                         external use a ComfyUI you already run (--comfyui-url)
                         none     projector app only, picture maker off
  --comfyui-url URL    ComfyUI address for external mode, e.g. http://192.168.1.5:8188
  -y, --yes            Do not ask; use defaults and the values given
  --dry-run            Check and show what would happen; change nothing
  --update             git pull, then rebuild and restart (keeps .env)
  --uninstall          Stop and remove the containers (keeps data and .env)
  --purge              With --uninstall: also delete models, images and .env
  -h, --help           Show this help

The same settings can come from the environment instead of flags:
SKETCHER_PORT, SKETCHER_BIND, SKETCHER_PIN, SKETCHER_COMFYUI, COMFYUI_URL.
EOF
}

say() { printf '%s\n' "$*"; }
step() { printf '\n==> %s\n' "$*"; }
warn() { printf 'Warning: %s\n' "$*" >&2; }
die() {
    printf 'Error: %s\n' "$*" >&2
    exit 1
}

# Commands that change something go through run, so --dry-run only prints them.
run() {
    if [ "$DRY_RUN" = 1 ]; then
        printf '  [dry run] %s\n' "$*"
    else
        "$@"
    fi
}

# ask "Question" "default": prints the answer (the default when not interactive).
ask() {
    if [ "$INTERACTIVE" = 1 ]; then
        if [ -n "$2" ]; then printf '%s [%s]: ' "$1" "$2" >&2; else printf '%s: ' "$1" >&2; fi
        read -r answer || answer=""
        printf '%s' "${answer:-$2}"
    else
        printf '%s' "$2"
    fi
}

# confirm "Question": yes with --yes, otherwise asks y/N.
confirm() {
    [ "$YES" = 1 ] && return 0
    [ "$INTERACTIVE" = 1 ] || return 1
    printf '%s [y/N]: ' "$1" >&2
    read -r answer || answer=""
    case "$answer" in [yY] | [yY][eE][sS]) return 0 ;; *) return 1 ;; esac
}

# ----- .env -----

env_get() {
    [ -f .env ] || return 0
    sed -n "s/^$1=//p" .env | tail -n 1
}

# Sets one key in .env, keeping every other line. The file stays 0600.
env_set() {
    if [ "$DRY_RUN" = 1 ]; then
        case "$1" in
            SKETCHER_PIN | SKETCHER_SECRET) printf '  [dry run] .env: %s=(hidden)\n' "$1" ;;
            *) printf '  [dry run] .env: %s=%s\n' "$1" "$2" ;;
        esac
        return 0
    fi
    (
        umask 077
        tmp=$(mktemp .env.XXXXXX)
        if [ -f .env ]; then
            grep -v "^$1=" .env >"$tmp" || true
        fi
        printf '%s=%s\n' "$1" "$2" >>"$tmp"
        mv "$tmp" .env
    )
    chmod 600 .env
}

random_hex() { od -An -tx1 -N32 /dev/urandom | tr -d ' \n'; }

random_pin() {
    while :; do
        n=$(od -An -tu2 -N2 /dev/urandom | tr -d ' \n')
        # 0..59999 maps evenly onto 0000..9999.
        if [ "$n" -lt 60000 ]; then
            printf '%04d' $((n % 10000))
            return 0
        fi
    done
}

valid_port() {
    case "$1" in '' | *[!0-9]*) return 1 ;; esac
    [ "$1" -ge 1 ] && [ "$1" -le 65535 ]
}

valid_pin() {
    case "$1" in '' | *[!0-9]*) return 1 ;; esac
    [ ${#1} -ge 4 ] && [ ${#1} -le 12 ]
}

# ----- Docker -----

linux_family() {
    [ -r /etc/os-release ] || return 1
    # shellcheck disable=SC1091
    family=$(. /etc/os-release && printf '%s %s' "${ID:-}" "${ID_LIKE:-}")
    case " $family " in
        *" debian "* | *" ubuntu "*) printf debian ;;
        *" fedora "* | *" rhel "* | *" centos "*) printf fedora ;;
        *) return 1 ;;
    esac
}

as_root() {
    if [ "$(id -u)" = 0 ]; then
        run "$@"
    else
        command -v sudo >/dev/null 2>&1 || die "this step needs root: install sudo or run as root"
        run sudo "$@"
    fi
}

install_docker() {
    say "Docker can be installed with Docker's official script (https://get.docker.com)."
    confirm "Install Docker Engine and Docker Compose now?" ||
        die "Docker is needed. Install it from https://docs.docker.com/engine/install/ and run ./install.sh again."
    script=$(mktemp)
    if [ "$DRY_RUN" = 1 ]; then
        run curl -fsSL https://get.docker.com -o "$script"
    else
        curl -fsSL https://get.docker.com -o "$script" || die "could not download https://get.docker.com"
    fi
    as_root sh "$script"
    rm -f "$script"
    if command -v systemctl >/dev/null 2>&1; then
        as_root systemctl enable --now docker
    fi
}

install_compose() {
    family=$1
    confirm "Docker Compose v2 is missing. Install the docker-compose-plugin package now?" ||
        die "Docker Compose v2 is needed: https://docs.docker.com/compose/install/linux/"
    case "$family" in
        debian)
            as_root apt-get update
            as_root apt-get install -y docker-compose-plugin ||
                as_root apt-get install -y docker-compose-v2
            ;;
        fedora)
            as_root dnf install -y docker-compose-plugin ||
                as_root dnf install -y docker-compose
            ;;
    esac
}

# Sets DOCKER to "docker" or "sudo docker", installing Docker when allowed.
find_docker() {
    os=$(uname -s)
    if ! command -v docker >/dev/null 2>&1; then
        if [ "$os" = Darwin ]; then
            die "Docker is not installed. Install Docker Desktop (https://www.docker.com/products/docker-desktop/) or OrbStack (https://orbstack.dev), start it, then run ./install.sh again."
        fi
        if linux_family >/dev/null; then
            install_docker
        else
            die "Docker is not installed. Install Docker Engine and the Compose plugin (https://docs.docker.com/engine/install/), then run ./install.sh again."
        fi
        if [ "$DRY_RUN" = 1 ]; then
            DOCKER=docker
            return 0
        fi
    fi
    if docker info >/dev/null 2>&1; then
        DOCKER=docker
    elif [ "$(id -u)" != 0 ] && command -v sudo >/dev/null 2>&1 && sudo docker info >/dev/null 2>&1; then
        DOCKER="sudo docker"
        say "Using sudo for Docker (your user is not in the docker group)."
    elif [ "$os" = Darwin ]; then
        die "Docker is installed but not running. Start Docker Desktop or OrbStack and run ./install.sh again."
    else
        die "Docker is installed but not running or not reachable. Try: sudo systemctl start docker"
    fi
    if ! $DOCKER compose version >/dev/null 2>&1; then
        if [ "$os" != Darwin ] && family=$(linux_family); then
            install_compose "$family"
        fi
        [ "$DRY_RUN" = 1 ] || $DOCKER compose version >/dev/null 2>&1 ||
            die "Docker Compose v2 ('docker compose') is needed: https://docs.docker.com/compose/install/"
    fi
}

compose() {
    # shellcheck disable=SC2086
    run $DOCKER compose "$@"
}

# NVIDIA GPU visible and the NVIDIA Container Toolkit installed.
gpu_ok() {
    command -v nvidia-smi >/dev/null 2>&1 && nvidia-smi -L >/dev/null 2>&1 || return 1
    if command -v nvidia-container-cli >/dev/null 2>&1 || command -v nvidia-ctk >/dev/null 2>&1; then
        return 0
    fi
    [ -n "${DOCKER:-}" ] && $DOCKER info 2>/dev/null | grep -qi nvidia
}

# Free GB where Docker keeps its volumes (empty when unknown).
docker_free_gb() {
    root=$($DOCKER info --format '{{.DockerRootDir}}' 2>/dev/null) || return 0
    [ -d "$root" ] || return 0
    df -Pk "$root" 2>/dev/null | awk 'NR == 2 { print int($4 / 1048576) }'
}

# ----- checks after starting -----

http_code() {
    curl -s -o /dev/null -w '%{http_code}' --max-time 10 -H 'Accept: text/html' "$1" || true
}

health_checks() {
    base=$1
    step "Checking $base"
    tries=0
    until [ "$(http_code "$base/login")" = 200 ]; do
        tries=$((tries + 1))
        [ "$tries" -lt 90 ] || die "the login page did not load. See: $DOCKER compose logs"
        sleep 1
    done
    say "OK /login loads"
    # Everything else sits behind the PIN.
    for page in / /src/app.js /api/health; do
        code=$(http_code "$base$page")
        case "$code" in
            302 | 401) say "OK $page is behind the PIN ($code)" ;;
            *) die "$page answered $code without a session; the PIN gate is not working" ;;
        esac
    done
    jar=$(mktemp)
    # The PIN goes through stdin, not the command line.
    if printf '{"pin":"%s"}' "$PIN" | curl -fsS -o /dev/null -c "$jar" \
        -H 'Content-Type: application/json' --data @- "$base/api/login"; then
        health=$(curl -fsS -b "$jar" "$base/api/health" || true)
        say "OK signing in with the PIN works"
        case "$health" in
            *'"pictures":true'*) PICTURES=on ;;
            *'"pictures":false'*) PICTURES=off ;;
            *) PICTURES=unknown ;;
        esac
        curl -fsS -o /dev/null -b "$jar" -X POST "$base/api/logout" || true
    else
        warn "could not sign in with the PIN from .env"
    fi
    rm -f "$jar"
}

# Can sketcher-imagine reach ComfyUI? Only a warning: it may still be starting.
comfyui_check() {
    wait_s=$1
    tries=0
    check='import os, httpx; httpx.get(os.environ["COMFYUI_URL"] + "/system_stats", timeout=5, trust_env=False).raise_for_status()'
    while :; do
        # shellcheck disable=SC2086
        if $DOCKER compose exec -T sketcher-imagine python -c "$check" >/dev/null 2>&1; then
            say "OK ComfyUI answers at $COMFYUI_URL"
            return 0
        fi
        tries=$((tries + 5))
        if [ "$tries" -ge "$wait_s" ]; then
            warn "ComfyUI at $COMFYUI_URL does not answer from the picture service yet. Check it is running and reachable from Docker containers; logs: $DOCKER compose logs comfyui"
            return 0
        fi
        sleep 5
    done
}

# ----- actions -----

uninstall() {
    find_docker
    step "Stopping Sketcher Studio"
    if [ "$PURGE" = 1 ]; then
        say "This deletes the containers, images, downloaded models (including the"
        say "17 GB FLUX checkpoint if bundled), .env (PIN and secret) and trusted-proxies.conf."
        confirm "Delete all of that?" || die "nothing deleted"
        compose --profile comfyui down --remove-orphans --volumes --rmi local
        run rm -f .env trusted-proxies.conf
        say "Removed. Saved pictures live in each browser and are not affected."
    else
        compose --profile comfyui down --remove-orphans
        say "Stopped and removed the containers. Models and .env are kept;"
        say "run ./install.sh to start again, or ./install.sh --uninstall --purge to delete them."
    fi
}

update() {
    command -v git >/dev/null 2>&1 || die "git is needed for --update"
    git rev-parse --git-dir >/dev/null 2>&1 || die "--update works in a git clone of the repository"
    step "Updating the code"
    run git pull --ff-only
    # Start the new copy of this script; the old one may have changed on disk.
    set -- --yes --pull
    [ "$DRY_RUN" = 1 ] && set -- "$@" --dry-run
    if [ "$DRY_RUN" = 1 ]; then
        say "  [dry run] would run: sh ./install.sh $*"
        DRY_RUN_UPDATE=1
        return 0
    fi
    exec sh ./install.sh "$@"
}

install() {
    step "Checking requirements"
    command -v curl >/dev/null 2>&1 || die "curl is needed (for example: sudo apt-get install curl)"
    [ -r /dev/urandom ] || die "/dev/urandom is needed to make secrets"
    find_docker
    say "OK Docker: $($DOCKER --version 2>/dev/null || echo unknown)"
    say "OK Compose: $($DOCKER compose version --short 2>/dev/null || echo unknown)"

    first=0
    [ -f .env ] || first=1

    # Port and address: flag, environment, .env, question, default.
    port=${OPT_PORT:-${SKETCHER_PORT:-$(env_get SKETCHER_PORT)}}
    if [ -z "$port" ]; then
        port=$(ask "Port for the web app" 8420)
    fi
    valid_port "$port" || die "port must be a number from 1 to 65535 (got '$port')"
    bind=${OPT_BIND:-${SKETCHER_BIND:-$(env_get SKETCHER_BIND)}}
    bind=${bind:-0.0.0.0}

    # PIN: a new value only when one is given, or on the first install.
    PIN=${OPT_PIN:-${SKETCHER_PIN:-}}
    pin_shown=0
    if [ -n "$PIN" ]; then
        valid_pin "$PIN" || die "the PIN must be 4 to 12 digits"
        pin_shown=1
    else
        PIN=$(env_get SKETCHER_PIN)
        if [ -z "$PIN" ]; then
            PIN=$(ask "PIN for the site, 4 to 12 digits (Enter for a random one)" "")
            [ -n "$PIN" ] || PIN=$(random_pin)
            valid_pin "$PIN" || die "the PIN must be 4 to 12 digits"
            pin_shown=1
        fi
    fi

    # Picture maker.
    has_gpu=0
    gpu_ok && has_gpu=1
    # Mode: flag, a URL flag (external), environment, .env, question.
    url=${OPT_COMFYUI_URL:-${COMFYUI_URL:-}}
    mode=$OPT_COMFYUI
    [ -n "$mode" ] || [ -z "$OPT_COMFYUI_URL" ] || mode=external
    [ -n "$mode" ] || mode=${SKETCHER_COMFYUI:-}
    [ -n "$mode" ] || [ -z "${COMFYUI_URL:-}" ] || mode=external
    [ -n "$mode" ] || mode=$(env_get SKETCHER_COMFYUI)
    if [ -z "$mode" ]; then
        say ""
        say "The picture maker turns a spoken or typed idea into line art with ComfyUI."
        if [ "$has_gpu" = 1 ]; then
            say "  bundled   run ComfyUI here on your NVIDIA GPU (downloads a 17 GB model)"
        else
            say "  (bundled is not offered: no NVIDIA GPU with the NVIDIA Container Toolkit found)"
        fi
        say "  external  use a ComfyUI you already run"
        say "  none      projector app only (you can add the picture maker later)"
        mode=$(ask "Picture maker" none)
    fi
    case "$mode" in
        bundled)
            if [ "$has_gpu" = 0 ]; then
                msg="bundled mode needs an NVIDIA GPU (nvidia-smi) and the NVIDIA Container Toolkit (https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html). Use --comfyui external or none instead."
                if [ "$DRY_RUN" = 1 ]; then warn "$msg (continuing: dry run)"; else die "$msg"; fi
            fi
            url=http://comfyui:8188
            profiles=comfyui
            ;;
        external)
            [ -n "$url" ] || url=$(env_get COMFYUI_URL)
            case "$url" in http://comfyui:8188 | "") url=$(ask "ComfyUI address (for example http://192.168.1.5:8188)" "") ;; esac
            case "$url" in
                http://?* | https://?*) ;;
                *) die "the ComfyUI address must start with http:// or https:// (got '$url')" ;;
            esac
            url=${url%/}
            # Inside the container, localhost is the container itself.
            case "$url" in
                http://localhost | http://localhost[:/]* | http://127.0.0.1 | http://127.0.0.1[:/]*)
                    rest=${url#http://}
                    rest=${rest#localhost}
                    rest=${rest#127.0.0.1}
                    url="http://host.docker.internal$rest"
                    say "Using $url so the container can reach ComfyUI on this machine."
                    ;;
            esac
            profiles=
            ;;
        none)
            url=
            profiles=
            ;;
        *) die "--comfyui must be bundled, external or none (got '$mode')" ;;
    esac
    COMFYUI_URL=$url

    if [ "$mode" = bundled ]; then
        free=$(docker_free_gb)
        if [ -n "$free" ] && [ "$free" -lt 30 ]; then
            warn "only ${free} GB free for Docker; the bundled picture maker needs about 30 GB (model and image)."
        fi
    fi

    step "Writing settings to .env"
    if [ "$first" = 1 ] && [ "$DRY_RUN" = 0 ]; then
        (umask 077 && : >.env)
    fi
    [ "$(env_get SKETCHER_PIN)" = "$PIN" ] || env_set SKETCHER_PIN "$PIN"
    # The session secret is made once and never replaced (a new one signs everyone out).
    if [ -z "$(env_get SKETCHER_SECRET)" ]; then
        env_set SKETCHER_SECRET "$(random_hex)"
    fi
    env_set SKETCHER_PORT "$port"
    env_set SKETCHER_BIND "$bind"
    env_set SKETCHER_COMFYUI "$mode"
    env_set COMFYUI_URL "$COMFYUI_URL"
    env_set COMPOSE_PROFILES "$profiles"
    if [ "$DRY_RUN" = 0 ]; then
        chmod 600 .env
        say "OK .env (readable only by you; never commit it)"
    fi

    if [ ! -e trusted-proxies.conf ]; then
        if [ "$DRY_RUN" = 1 ]; then
            say "  [dry run] would create trusted-proxies.conf (trusts nobody)"
        else
            cat >trusted-proxies.conf <<'EOF'
# Reverse proxies nginx trusts to name the real client with CF-Connecting-IP,
# one "<address or CIDR> 1;" per line, for example the Docker network address
# of a cloudflared container:  172.18.0.0/16 1;
# Empty trusts nobody, which is safe. Restart after editing:
#   docker compose restart sketcher-web
EOF
        fi
    fi

    if [ "$mode" = bundled ]; then
        step "Getting the FLUX.1-schnell model (about 17 GB, resumes if stopped)"
        compose --profile comfyui run --rm comfyui-model
    else
        # Switching away from bundled: stop a ComfyUI left from before.
        if [ "$DRY_RUN" = 0 ]; then
            # shellcheck disable=SC2086
            $DOCKER compose --profile comfyui rm --stop --force comfyui comfyui-model >/dev/null 2>&1 || true
        fi
    fi

    step "Building and starting"
    if [ "$PULL" = 1 ]; then
        compose build --pull
    fi
    compose up -d --build --remove-orphans

    case "$bind" in 0.0.0.0 | "::" | "") host=127.0.0.1 ;; *) host=$bind ;; esac
    base="http://$host:$port"
    PICTURES=unknown
    if [ "$DRY_RUN" = 1 ]; then
        say "  [dry run] would check $base/login, /, /src/app.js and /api/health"
    else
        health_checks "$base"
        if [ "$mode" != none ]; then
            if [ "$mode" = bundled ]; then comfyui_check 180; else comfyui_check 10; fi
        fi
    fi

    lan=""
    if [ "$bind" = 0.0.0.0 ]; then
        if command -v hostname >/dev/null 2>&1 && hostname -I >/dev/null 2>&1; then
            lan=$(hostname -I | awk '{ print $1 }')
        elif command -v ipconfig >/dev/null 2>&1; then
            lan=$(ipconfig getifaddr en0 2>/dev/null || true)
        fi
    fi

    step "Done"
    say "Open:  http://localhost:$port"
    [ -z "$lan" ] || say "       http://$lan:$port (other devices; see HTTPS below)"
    if [ "$pin_shown" = 1 ]; then
        say "PIN:   $PIN   (write it down; it is also in .env as SKETCHER_PIN)"
    else
        say "PIN:   unchanged (SKETCHER_PIN in .env; pass --pin to change it)"
    fi
    case "$mode" in
        none) say "Picture maker: off (run ./install.sh --comfyui external or bundled to add it)" ;;
        *) say "Picture maker: $mode, ComfyUI at $COMFYUI_URL (health: $PICTURES)" ;;
    esac
    say ""
    say "HTTPS: browsers only allow Web Bluetooth on https:// pages or on localhost."
    say "From another device, put Sketcher Studio behind HTTPS, for example a"
    say "Cloudflare Tunnel or a reverse proxy such as Caddy. See README.md."
}

# ----- main -----

main() {
    YES=0 DRY_RUN=0 PURGE=0 PULL=0 ACTION=install
    OPT_PORT="" OPT_BIND="" OPT_PIN="" OPT_COMFYUI="" OPT_COMFYUI_URL=""
    DRY_RUN_UPDATE=0
    while [ $# -gt 0 ]; do
        case "$1" in
            -y | --yes) YES=1 ;;
            --dry-run) DRY_RUN=1 ;;
            --port) OPT_PORT=${2:?--port needs a value}; shift ;;
            --port=*) OPT_PORT=${1#*=} ;;
            --bind) OPT_BIND=${2:?--bind needs a value}; shift ;;
            --bind=*) OPT_BIND=${1#*=} ;;
            --pin) OPT_PIN=${2:?--pin needs a value}; shift ;;
            --pin=*) OPT_PIN=${1#*=} ;;
            --comfyui) OPT_COMFYUI=${2:?--comfyui needs a value}; shift ;;
            --comfyui=*) OPT_COMFYUI=${1#*=} ;;
            --comfyui-url) OPT_COMFYUI_URL=${2:?--comfyui-url needs a value}; shift ;;
            --comfyui-url=*) OPT_COMFYUI_URL=${1#*=} ;;
            --uninstall) ACTION=uninstall ;;
            --purge) PURGE=1 ;;
            --update) ACTION=update ;;
            --pull) PULL=1 ;;
            -h | --help)
                usage
                exit 0
                ;;
            *)
                usage >&2
                die "unknown option: $1"
                ;;
        esac
        shift
    done
    if [ "$PURGE" = 1 ] && [ "$ACTION" != uninstall ]; then
        die "--purge only goes with --uninstall"
    fi
    INTERACTIVE=0
    if [ "$YES" = 0 ] && [ -t 0 ] && [ -t 1 ]; then
        INTERACTIVE=1
    fi
    [ "$DRY_RUN" = 0 ] || say "Dry run: nothing will be changed."

    cd "$(dirname "$0")"
    [ -f docker-compose.yml ] && [ -f deploy/nginx.conf ] ||
        die "run this from the sketcher-web repository"

    case "$ACTION" in
        uninstall) uninstall ;;
        update)
            update
            [ "$DRY_RUN_UPDATE" = 0 ] || install
            ;;
        install) install ;;
    esac
}

# On one line, so the whole script is read before anything runs (--update
# replaces this file while it runs).
main "$@"; exit $?
