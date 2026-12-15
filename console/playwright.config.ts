import { defineConfig } from "@playwright/test";

/**
 * End-to-end tests of the console against the REAL backend. They need the console environment
 * running (see console/README.md: ops/console/start-console-env.ps1) and the console served on
 * CONSOLE_URL. They are not mocks: every business outcome they check was produced by the backend.
 * Run them against a freshly started environment; they use up the findings they work on.
 */
// Slow-host knob (default 1): multiplies the test and assertion timeouts. The AP-4 host has 7.4 GB of RAM and, with a
// browser, an IDE and Docker running, API calls of 10 to 70 s were measured; the product is not changed for that.
const SCALE = Math.max(1, Number(process.env.E2E_TIMEOUT_SCALE ?? "1") || 1);

export default defineConfig({
  testDir: "./e2e",
  timeout: 90_000 * SCALE,
  expect: { timeout: 15_000 * SCALE },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [["list"], ["html", { open: "never" }]],
  use: {
    baseURL: process.env.CONSOLE_URL ?? "http://localhost:3100",
    // Test-only: the hardened local stacks use a local certificate authority that browsers do not trust.
    // Set CONSOLE_INSECURE_TLS=1 only for those runs (docs/AP_4_HARDENED_STACK.md). Never for a hosted URL.
    ignoreHTTPSErrors: process.env.CONSOLE_INSECURE_TLS === "1",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
    viewport: { width: 1440, height: 900 },
  },
  projects: [{ name: "chromium", use: { browserName: "chromium" } }],
});
