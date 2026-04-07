// src/test/pages/FlashSalePage.test.tsx
import { describe, it, expect, vi, beforeEach } from "vitest";
import { render, screen, waitFor, act } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { QueryClientProvider, QueryClient } from "@tanstack/react-query";
import { http, HttpResponse } from "msw";
import { server } from "../mocks/server";
import FlashSalePage from "@/pages/FlashSalePage";
import { useAuthStore } from "@/stores/authStore";

// ─────────────────────────────────────────────────────────────────────
// Mocking @stomp/stompjs
//
// The real StompClient opens a real WebSocket connection, which fails
// in jsdom (no real network, no SockJS transport). We mock the entire
// module so we can:
//   1. Prevent real connection attempts
//   2. Manually trigger onConnect and subscription callbacks
//      to simulate WebSocket inventory updates in tests
//
// vi.mock() is hoisted to the top of the file by Vitest (like jest.mock),
// so even though it's written below the imports, it runs before them.
// ─────────────────────────────────────────────────────────────────────
const mockSubscribe = vi.fn();
const mockActivate = vi.fn();
const mockDeactivate = vi.fn();

// onConnect callback captured so tests can trigger it manually
let capturedOnConnect: (() => void) | null = null;
// subscription callback captured so tests can push fake WS messages
let capturedSubscriptionCallback: ((msg: { body: string }) => void) | null =
  null;

vi.mock("@stomp/stompjs", () => ({
  Client: vi.fn().mockImplementation((config: { onConnect: () => void }) => {
    capturedOnConnect = config.onConnect;

    return {
      activate: mockActivate.mockImplementation(() => {
        // Simulate immediate connection by calling onConnect synchronously.
        // The real STOMP client connects asynchronously (100–500ms). In tests,
        // we want deterministic timing — triggering onConnect immediately
        // means we never have to await an arbitrary delay.
        if (capturedOnConnect) capturedOnConnect();
      }),
      deactivate: mockDeactivate,
      subscribe: mockSubscribe.mockImplementation(
        (_topic: string, callback: (msg: { body: string }) => void) => {
          capturedSubscriptionCallback = callback;
        },
      ),
    };
  }),
}));

vi.mock("sockjs-client", () => ({ default: vi.fn() }));

function renderFlashSalePage(productId = "p1") {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <MemoryRouter initialEntries={[`/flash-sale/${productId}`]}>
      <QueryClientProvider client={queryClient}>
        <Routes>
          <Route path="/flash-sale/:id" element={<FlashSalePage />} />
        </Routes>
      </QueryClientProvider>
    </MemoryRouter>,
  );
}

describe("FlashSalePage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    capturedOnConnect = null;
    capturedSubscriptionCallback = null;

    // Set auth state — flash sale requires authentication to purchase
    useAuthStore.setState({
      isAuthenticated: true,
      userId: "user-001",
      token: "mock-token",
      refreshToken: "mock-refresh",
      role: "CUSTOMER",
    });

    // Default product MSW handler
    server.use(
      http.get("/api/v1/products/:id", () => {
        return HttpResponse.json({
          id: "p1",
          name: "Flash Widget",
          price: 49.99,
          flashSalePrice: 19.99,
          flashSaleActive: true,
          flashSaleEndTime: new Date(Date.now() + 60_000).toISOString(), // 1 min from now
          imageUrl: null,
        });
      }),
    );
  });

  it("shows loading spinner before WebSocket delivers stock", () => {
    // capturedSubscriptionCallback is null before WebSocket connects.
    // The component should show a spinner, not a broken UI.
    renderFlashSalePage();
    expect(
      screen.getByRole("status") ?? screen.getByTestId("spinner"),
    ).toBeTruthy();
  });

  it("renders stock count after WebSocket inventory push", async () => {
    renderFlashSalePage();

    // Simulate WebSocket delivering an inventory update.
    // act() wraps state updates that happen outside React's normal event system.
    // Without act(), React Testing Library warns about unhandled state updates
    // because the subscription callback runs outside React's batching.
    await act(async () => {
      capturedSubscriptionCallback?.({
        body: JSON.stringify({
          productId: "p1",
          availableStock: 7,
          reservedStock: 3,
          timestamp: new Date().toISOString(),
        }),
      });
    });

    await waitFor(() => {
      expect(screen.getByText(/7 left in stock/i)).toBeInTheDocument();
    });
  });

  it("shows optimistic stock decrement immediately on Buy click", async () => {
    renderFlashSalePage();
    const user = userEvent.setup();

    // Deliver initial stock via WebSocket
    await act(async () => {
      capturedSubscriptionCallback?.({
        body: JSON.stringify({
          productId: "p1",
          availableStock: 5,
          reservedStock: 0,
          timestamp: new Date().toISOString(),
        }),
      });
    });

    await waitFor(() => {
      expect(screen.getByText(/5 left in stock/i)).toBeInTheDocument();
    });

    // Mock the order API to delay — this lets us observe the optimistic
    // state BEFORE the API response arrives
    server.use(
      http.post("/api/v1/orders", async () => {
        await new Promise((resolve) => setTimeout(resolve, 100));
        return HttpResponse.json({ orderId: "order-001", status: "COMPLETED" });
      }),
    );

    // Click Buy Now
    await user.click(screen.getByRole("button", { name: /buy now/i }));

    // Immediately after click, BEFORE the API responds, stock should show 4.
    // This is useOptimistic in action — the UI predicts the outcome.
    expect(screen.getByText(/4 left in stock/i)).toBeInTheDocument();
  });

  it("reverts optimistic stock on order failure", async () => {
    renderFlashSalePage();
    const user = userEvent.setup();

    await act(async () => {
      capturedSubscriptionCallback?.({
        body: JSON.stringify({
          productId: "p1",
          availableStock: 3,
          reservedStock: 0,
          timestamp: new Date().toISOString(),
        }),
      });
    });

    await waitFor(() => {
      expect(screen.getByText(/3 left in stock/i)).toBeInTheDocument();
    });

    // Order API fails — simulates sold-out race condition
    server.use(
      http.post("/api/v1/orders", () => {
        return HttpResponse.json(
          { title: "Conflict", detail: "Insufficient stock", status: 409 },
          { status: 409 },
        );
      }),
    );

    await user.click(screen.getByRole("button", { name: /buy now/i }));

    // After error, optimistic decrement reverts — stock goes back to 3
    await waitFor(() => {
      expect(screen.getByText(/3 left in stock/i)).toBeInTheDocument();
      expect(screen.getByText(/insufficient stock/i)).toBeInTheDocument();
    });
  });

  it("shows Sold Out state when stock reaches 0", async () => {
    renderFlashSalePage();

    await act(async () => {
      capturedSubscriptionCallback?.({
        body: JSON.stringify({
          productId: "p1",
          availableStock: 0,
          reservedStock: 10,
          timestamp: new Date().toISOString(),
        }),
      });
    });

    await waitFor(() => {
      expect(screen.getByText(/sold out/i)).toBeInTheDocument();
      expect(screen.getByRole("button", { name: /sold out/i })).toBeDisabled();
    });
  });

  it("disconnects WebSocket on unmount to prevent memory leaks", async () => {
    const { unmount } = renderFlashSalePage();

    await act(async () => {
      capturedSubscriptionCallback?.({
        body: JSON.stringify({
          productId: "p1",
          availableStock: 5,
          reservedStock: 0,
          timestamp: new Date().toISOString(),
        }),
      });
    });

    unmount();

    // deactivate() must be called exactly once on unmount.
    // If it's called 0 times: WebSocket leaks.
    // If it's called >1 times: STOMP protocol error (double-close).
    expect(mockDeactivate).toHaveBeenCalledTimes(1);
  });
});
