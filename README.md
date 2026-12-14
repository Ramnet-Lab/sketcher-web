# Sketcher Studio

A web app that drives the **Flycatcher smART Sketcher 2.0** drawing projector from a
browser over Bluetooth, so a child can pick a picture, project it onto paper and trace
it. It replaces the vendor's phone app with one page that runs in Chrome or Edge.

It has:

- **A projector app.** Connect over Web Bluetooth, send any picture to the projector,
  step through multi-step drawings with the projector's own Next/Previous buttons, and
  set the brightness. It reconnects by itself when the link drops.
- **A drawing library.** 651 ready-made line drawings in categories (step-by-step
  drawings, faces, dinosaurs, houses, ...), searchable.
- **My picture.** Upload any photo or picture and turn it into a line drawing, outline,
  black-and-white or colour image for the projector. Uploads are kept in the browser.
- **A picture maker (optional).** The child says or types an idea ("a dinosaur eating
  ice cream"). Speech is transcribed with Whisper and the picture is drawn as clean line
  art by FLUX.1-schnell running in ComfyUI, then sent to the projector.
- **A PIN gate.** Every page, file and API call needs a session that is only given out
  after typing the site's PIN, with lockouts against guessing.

| Drawing library | Picture maker |
| --- | --- |
| ![The Pictures tab with the drawing library](docs/pictures.png) | ![The Make a picture tab](docs/picture-maker.png) |
| **PIN page** | **Picture maker not set up** |
| ![The PIN pad shown before anything else](docs/login.png) | ![The Make a picture tab when no ComfyUI is configured](docs/not-set-up.png) |

## Supported browsers

The projector is driven with [Web Bluetooth](https://developer.mozilla.org/docs/Web/API/Web_Bluetooth_API),
which only some browsers have:

| Works | Does not work |
| --- | --- |
| Chrome and Edge on Windows, macOS, Linux and ChromeOS | Firefox (no Web Bluetooth) |
| Chrome on Android | Safari on macOS, iPhone and iPad (no Web Bluetooth) |
| iPad and iPhone through the Bluefy browser (App Store) | Chrome and Edge on iPhone and iPad (they use Safari's engine) |

Web Bluetooth also needs a secure page: **https://** or **http://localhost**. Opening
the app as `http://192.168.x.x:8420` from another device loads it, but the Connect
button cannot work there. See [HTTPS](#https-and-remote-access).

## Requirements

- Linux or macOS with [Docker](https://docs.docker.com/engine/install/) and Docker
  Compose v2. On Debian, Ubuntu and Fedora-family Linux the installer can install them
  for you. On macOS install [Docker Desktop](https://www.docker.com/products/docker-desktop/)
  or [OrbStack](https://orbstack.dev) first.
- `curl` and `git`.
- About 2 GB of disk for the app and the speech model.
- For the bundled picture maker only: an NVIDIA GPU, the NVIDIA driver, the
  [NVIDIA Container Toolkit](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html)
  and about 30 GB more disk. See [AI integrations](#ai-integrations).

## Quick start

```sh
git clone https://github.com/Ramnet-Lab/sketcher-web.git
cd sketcher-web
./install.sh
```

The installer asks three questions (port, PIN, picture maker), writes `.env`, builds and
starts the containers, checks that the PIN gate is working, and prints:

```
Open:  http://localhost:8420
PIN:   4821   (write it down; it is also in .env as SKETCHER_PIN)
```

Open the address in Chrome or Edge on the same computer, type the PIN, and press
**Connect** to pair the projector.

To install without questions:

```sh
./install.sh --yes --port 8420 --comfyui none
```

`./install.sh --help` lists every option. Every option can also be given as an
environment variable (`SKETCHER_PORT`, `SKETCHER_BIND`, `SKETCHER_PIN`,
`SKETCHER_COMFYUI`, `COMFYUI_URL`).

## Install modes

The picture maker needs [ComfyUI](https://github.com/comfyanonymous/ComfyUI). Choose
one of three modes with `--comfyui` (or answer the question):

| Mode | What it does |
| --- | --- |
| `none` | The projector app, drawing library and My picture only. The Make a picture tab says the picture maker is not set up. Nothing is downloaded beyond the app. |
| `external` | Use a ComfyUI you already run: `./install.sh --comfyui external --comfyui-url http://192.168.1.5:8188`. A ComfyUI on the same machine can be given as `http://localhost:8188`; the installer changes it to `http://host.docker.internal:8188` so the container can reach it. |
| `bundled` | Run ComfyUI in a container on this machine's NVIDIA GPU. The installer downloads `flux1-schnell-fp8.safetensors` (17 GB, checked against its SHA-256) into a Docker volume. The download resumes if it is interrupted; run `./install.sh` again to continue. Only offered when `nvidia-smi` works and the NVIDIA Container Toolkit is installed. |

You can change mode at any time by running the installer again with a new `--comfyui`
value. Your PIN and session secret are kept.

`./install.sh --dry-run` shows what would happen (including the checks for bundled
mode) without changing anything.

## Configuration

Settings live in `.env` next to `docker-compose.yml`. The installer writes it with mode
`600`; it is in `.gitignore` and must never be committed. `.env.example` lists every key:

| Key | Meaning |
| --- | --- |
| `SKETCHER_PIN` | The site's PIN, 4 to 12 digits. Changing it signs every device out. |
| `SKETCHER_SECRET` | Signs session cookies. At least 32 random characters, made once by the installer and never replaced by it. A new value signs every device out. |
| `SKETCHER_PORT` | Port the web app listens on (default `8420`). |
| `SKETCHER_BIND` | Address to listen on (default `0.0.0.0`, all). Use `127.0.0.1` to allow only this computer and a reverse proxy on it. |
| `SKETCHER_COMFYUI` | `bundled`, `external` or `none`, used by the installer. |
| `COMFYUI_URL` | ComfyUI's address as seen from inside the `sketcher-imagine` container. Empty turns the picture maker off. |
| `COMPOSE_PROFILES` | `comfyui` in bundled mode, so a plain `docker compose up -d` also starts ComfyUI. |

After editing `.env` by hand, apply it with `docker compose up -d`. To change the PIN,
run `./install.sh --pin 123456` (or edit `.env`).

`trusted-proxies.conf` (also made by the installer, also ignored by git) lists reverse
proxies that nginx may trust to name the real client. See the next section.

## HTTPS and remote access

Browsers only allow Bluetooth on `https://` pages and on `http://localhost`. On the
computer running Sketcher Studio, `http://localhost:8420` works as is. To use it from a
tablet, phone or another computer, put it behind HTTPS:

- **Cloudflare Tunnel.** Run `cloudflared` and point a public hostname at
  `http://<this machine>:8420`. No ports need to be opened on your router.
- **A reverse proxy** such as Caddy, Traefik or nginx with a certificate, forwarding to
  port 8420.

Everything stays behind the PIN either way. By default nginx trusts no proxy, so all
requests that arrive through one proxy are counted as one client for the PIN lockouts
(5 wrong PINs lock that client out for 10 minutes). When you use a Cloudflare Tunnel,
add the `cloudflared` container's address to `trusted-proxies.conf` so each visitor is
told apart by the `CF-Connecting-IP` header cloudflared sets, and the session cookie is
marked `Secure`:

```
# trusted-proxies.conf: one "<address or CIDR> 1;" per line
172.18.0.0/16 1;
```

Then `docker compose restart sketcher-web`. Only add addresses that you control:
a trusted address can claim to be any client.

## Updating and uninstalling

```sh
./install.sh --update             # git pull, pull newer base images, rebuild, restart
./install.sh --uninstall          # stop and remove the containers; keep models and .env
./install.sh --uninstall --purge  # also delete the models, images, .env and trusted-proxies.conf
```

`--purge` asks first (unless `--yes` is given). Pictures saved in **My picture** live in
each browser and are not affected by either.

## Using the projector

1. Turn the projector on. Open the app in a supported browser and type the PIN.
2. Press **Connect** and pick `smART_sketcher2.0` in the browser's Bluetooth chooser.
   After the first time, Chrome can reconnect by itself when the page loads (Chrome on
   desktop needs `chrome://flags/#enable-web-bluetooth-new-permissions-backend` turned on
   for that; the app shows a hint when it is missing).
3. Pick a drawing in **Pictures**, upload one in **My picture**, or make one in
   **Make a picture**, then press **Send to projector**. A picture takes a few seconds.
4. For step-by-step drawings, the projector's own Next and Previous buttons move
   between steps.

**Troubleshooting.** The Troubleshooting section under the brightness slider has:

- **Transfer mode.** How each line of the picture is written over Bluetooth. The
  default, *line* (one 320-byte write with response per line), is the one confirmed on
  real hardware. Try another mode only if pictures arrive garbled or never finish.
- **The projector log**: device and characteristic found, notifications, timeouts and
  reconnect attempts. **Copy log** copies it for a bug report.

Common problems:

- *"This page needs a secure connection" or "This browser can't talk to the
  projector".* The page is not on https:// or localhost, or the browser has no Web
  Bluetooth (see [Supported browsers](#supported-browsers)).
- *The chooser shows nothing.* The projector is off, asleep, or still connected to a
  phone running the vendor app. Close that app and try again.
- *iPhone or iPad.* Use the Bluefy browser.

## AI integrations

Both run on your own hardware: no audio, text or picture is sent to a cloud service.
They live in the `sketcher-imagine` service (`server/`), a small Starlette app that the
browser reaches through nginx at `/api/`. The browser never talks to ComfyUI directly.

### Speech to text: Whisper

- Model: [faster-whisper](https://github.com/SYSTRAN/faster-whisper) `small`, English,
  on the CPU with int8 weights (so the GPU stays free for pictures).
- It runs inside `sketcher-imagine`. The model (about 460 MB) is downloaded from
  Hugging Face on first start into the `models` volume and reused after that.
- Endpoint: `POST /api/listen` with the raw recording (`audio/webm`, `audio/mp4`,
  `audio/ogg` or `audio/wav`). Limits: 2 MB and 15 seconds per clip, one transcription
  at a time, 20 per minute and 300 per day per client. A few-second clip took about 1 to
  1.4 seconds once warm, measured on a 16-thread server CPU.
- The transcript only fills the idea box. Nothing is drawn until **Make it!** is pressed,
  and recordings and transcripts are never logged or stored.
- Browsers that cannot record fall back to the browser's own speech recognition or the
  keyboard's dictation button.

### Pictures: FLUX.1-schnell in ComfyUI

- Model: **FLUX.1-schnell**, the single-file fp8 checkpoint
  [`flux1-schnell-fp8.safetensors`](https://huggingface.co/Comfy-Org/flux1-schnell)
  from Comfy-Org (17 GB; model, text encoders and VAE in one file). FLUX.1-schnell is
  released by Black Forest Labs under the Apache 2.0 license.
- Workflow: [`server/workflow.json`](server/workflow.json), a ComfyUI API-format graph:
  `CheckpointLoaderSimple` (node 1), positive prompt `CLIPTextEncode` (node 2), empty
  negative prompt (node 3), `EmptySD3LatentImage` 640x512 (node 4), `KSampler` with
  4 steps, cfg 1.0, euler/simple (node 5), `VAEDecode` (node 6) and `PreviewImage`
  (node 7). The service fills in the subject and a random seed per picture.
- Editing the prompt: the style text is node 2's `text` in `server/workflow.json`.
  `{subject}` is replaced with what the child asked for (cleaned up: "can you draw me a
  DINOSAUR!" becomes "a dinosaur"). Keep `{subject}` in it, then rebuild with
  `docker compose up -d --build`. Requests are limited to 300 characters. The word
  filter in `server/safety.py` ships with an empty list, so no subject is refused
  unless you add terms to it.
- Post-processing: the 640x512 result (the projector's 5:4 shape) is converted to pure
  black and white, solid black areas wider than a few pixels are hollowed into outlines
  so everything can be traced, and the PNG metadata (which would contain the prompt)
  is removed. The browser then scales it to the projector's 160x128.
- Time: measured on an NVIDIA RTX 4000 Ada (20 GB), a picture takes about 3 to 6 seconds
  once the model is loaded. The first picture after ComfyUI starts took about 64 seconds
  while the 17 GB checkpoint was read from disk; the service gives up on a picture after 105 seconds
  with a friendly "try again" message, so a very slow first load may need one retry.
  Your times will depend on the GPU and disk.
- GPU: the bundled container needs an NVIDIA GPU. 12 GB of VRAM or more is a comfortable
  fit for the fp8 checkpoint at this size; ComfyUI can work with less by offloading to
  system memory, more slowly. Plan on 32 GB of system RAM. One picture is made at a time.

**Using an existing ComfyUI.** Any ComfyUI that can run the workflow works, on any GPU
it supports: put `flux1-schnell-fp8.safetensors` in its `models/checkpoints/` folder and
run `./install.sh --comfyui external --comfyui-url http://<host>:<port>`. The service
uses ComfyUI's HTTP API (`/prompt`, `/history`, `/view`, `/queue`, `/interrupt`), so the
node class names in `workflow.json` and the checkpoint name in node 1 must exist in that
ComfyUI. To use a different checkpoint or sampler, edit `workflow.json` to match your
setup, keeping the node ids 1, 2, 5 and 7 that the service fills in and reads back, and
the 640x512 output size.

**Running the bundled ComfyUI.** In bundled mode `docker compose` builds a ComfyUI image
(ComfyUI v0.48.2 on the official PyTorch CUDA 12.6 image), and a small `comfyui-model`
job downloads the checkpoint into the `comfyui-models` volume first. ComfyUI is not
published on a port: only `sketcher-imagine` reaches it, at `http://comfyui:8188`. Logs:
`docker compose logs -f comfyui`.

## Security notes

- nginx asks the service before serving anything (`auth_request`). Without a valid
  session a page load is redirected to `/login` and every other request gets `401`.
  Only `GET /login` and `POST /api/login` are open.
- Sessions are signed cookies (HttpOnly, SameSite=Strict, 30 days). Five wrong PINs in
  10 minutes lock a client out for 10 minutes; 30 wrong PINs in an hour from anyone lock
  all PIN entry for an hour.
- The picture service runs as a non-root user in a read-only container with all Linux
  capabilities dropped. Only nginx publishes a port.

## Development

The front end is plain ES modules with no build step and no runtime dependencies.

```sh
python3 -m http.server 8080       # serve the app (the picture maker shows as asleep)
node --test                        # unit tests for src/
```

Server tests (Python 3.12):

```sh
python3 -m venv .venv && .venv/bin/pip install -r server/requirements-test.txt
cd server && ../.venv/bin/python -m pytest -q
```

Browser tests with Playwright (not a project dependency; see the comment at the top of
`e2e/playwright.config.mjs`):

```sh
mkdir -p /tmp/pw && npm i --prefix /tmp/pw @playwright/test && npx --prefix /tmp/pw playwright install chromium
ln -sfn /tmp/pw/node_modules e2e/node_modules
/tmp/pw/node_modules/.bin/playwright test -c e2e/playwright.config.mjs
```

`CONTRACT.md` describes every module and the `/api/` endpoints.

## Project layout

```
index.html, styles.css   the page
src/                     protocol.js (projector commands), ble.js (Web Bluetooth),
                         app.js, library.js, image-tools.js, saved-pictures.js,
                         imagine.js (picture maker tab)
drawings/                the drawing library and its manifest
server/                  sketcher-imagine: PIN/sessions, Whisper, ComfyUI client
docker-compose.yml       the generic install used by install.sh
install.sh               installer, updater and uninstaller
deploy/                  nginx.conf (shared), and the maintainer's own server deploy
test/, e2e/              unit tests and Playwright tests
reference/               read-only copy of open-sketcher (see Credits)
docs/                    screenshots
```

## Credits and licenses

- [zhikom/open-sketcher](https://github.com/zhikom/open-sketcher) (MIT), copied read-only
  in `reference/open-sketcher`: the drawing library and the most robust Bluetooth
  client, which this app's protocol handling follows.
- The drawings have their own notices in
  [`drawings/LICENSE-NOTICES.md`](drawings/LICENSE-NOTICES.md).
- [megakode/smart-sketcher-tools](https://github.com/megakode/smart-sketcher-tools):
  protocol notes in its README were used for facts about the projector's protocol. It
  has no license, so none of its code is included or copied here.
- FLUX.1-schnell by Black Forest Labs (Apache 2.0); the fp8 checkpoint is packaged by
  Comfy-Org. Whisper by OpenAI (MIT), run with SYSTRAN's faster-whisper (MIT).
  ComfyUI (GPL-3.0) is downloaded and built by the bundled mode, not included here.

smART Sketcher is a trademark of Flycatcher. This project is not affiliated with or
endorsed by Flycatcher.
