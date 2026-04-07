// playwright.config.ts
import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
  testDir: "./src/test/e2e",
  fullyParallel: true,
  // Fail the CI pipeline if any test.only() is accidentally committed
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 2 : 0,
  workers: process.env.CI ? 1 : undefined,

  reporter: [["html", { open: "never" }], ["list"]],

  use: {
    baseURL: "<http://localhost:5173>",
    // Capture traces on failure for post-mortem debugging.
    // The trace file can be opened with: npx playwright show-trace trace.zip
    trace: "on-first-retry",
    screenshot: "only-on-failure",
    video: "retain-on-failure",
  },

  projects: [
    {
      name: "chromium",
      use: { ...devices["Desktop Chrome"] },
    },
    {
      name: "Mobile Safari",
      use: { ...devices["iPhone 13"] },
    },
  ],

  // Start the Vite dev server before running E2E tests.
  // Playwright waits until the server is ready (responds to baseURL) before
  // running the first test — no manual `npm run dev` needed in CI.
  webServer: {
    command: "npm run dev",
    url: "<http://localhost:5173>",
    reuseExistingServer: !process.env.CI,
    timeout: 30_000,
  },
});
