// Playwright is not a project dependency. Install it anywhere and make it
// resolvable from this folder with a git-ignored symlink, then run:
//   mkdir -p /tmp/pw && npm i --prefix /tmp/pw @playwright/test && npx --prefix /tmp/pw playwright install chromium
//   ln -sfn /tmp/pw/node_modules e2e/node_modules
//   /tmp/pw/node_modules/.bin/playwright test -c e2e/playwright.config.mjs
// This folder sits outside test/ so a bare `node --test` does not pick it up.
import { fileURLToPath } from "node:url";
import os from "node:os";
import path from "node:path";

const root = fileURLToPath(new URL("..", import.meta.url));
const port = Number(process.env.E2E_PORT || 8765);

export default {
  testDir: ".",
  testMatch: "*.spec.mjs",
  outputDir: process.env.E2E_OUT || path.join(os.tmpdir(), "sketcher-web-e2e"),
  reporter: "list",
  use: {
    baseURL: `http://localhost:${port}`,
    browserName: "chromium",
    // A fake microphone that is always allowed, for the Tell me! recording tests.
    launchOptions: { args: ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"] },
  },
  webServer: {
    command: `python3 -m http.server ${port} --bind 127.0.0.1`,
    cwd: root,
    url: `http://localhost:${port}/index.html`,
    reuseExistingServer: true,
  },
};
