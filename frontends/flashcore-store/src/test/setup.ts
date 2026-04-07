// src/test/setup.ts
import "@testing-library/jest-dom";
import { server } from "./mocks/server";
import { beforeAll, afterAll, afterEach } from "vitest";

// MSW Service Worker setup for tests.
// In tests, MSW uses a Node.js request interception layer (not a Service Worker)
// because jsdom has no Service Worker API. The same handler definitions work in
// both browser (Service Worker) and test (Node interceptor) environments.
beforeAll(() => server.listen({ onUnhandledRequest: "error" }));
afterEach(() => server.resetHandlers()); // Reset per-test overrides
afterAll(() => server.close());
