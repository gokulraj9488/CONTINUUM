import { defineConfig } from "@playwright/test";

/**
 * End-to-end tests of the console against the REAL backend. They need the console environment
 * running (see console/README.md: ops/console/start-console-env.ps1) and the console served on
 * CONSOLE_URL. They are not mocks: every business outcome they check was produced by the backend.
 * Run them against a freshly started environment; they use up the findings they work on.
 */
export default defineConfig({
  testDir: "./e2e",
  timeout: 90_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [["list"], ["html", { open: "never" }]],
  use: {
    baseURL: process.env.CONSOLE_URL ?? "http://localhost:3100",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
    viewport: { width: 1440, height: 900 },
  },
  projects: [{ name: "chromium", use: { browserName: "chromium" } }],
});
