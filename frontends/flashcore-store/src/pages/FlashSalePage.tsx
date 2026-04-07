// src/pages/FlashSalePage.tsx
//
// React 19 useOptimistic:
// When a user clicks "Buy Now," the actual API call takes 200–800ms.
// During that time, showing a spinner is acceptable for a shopping cart add.
// But for a flash sale with limited stock, users need INSTANT visual feedback
// that their click was registered — the psychological experience of a flash sale
// depends on feeling "I got there first."
//
// useOptimistic allows you to show a predicted UI state immediately,
// then automatically revert to the real state when the async action completes.
//
// const [optimisticStock, setOptimisticStock] = useOptimistic(
//   realStock,                          // the real value from the server
//   (current, decrement) => current - decrement  // the optimistic updater
// )
//
// When "Buy Now" is clicked:
//   1. setOptimisticStock(1) runs SYNCHRONOUSLY — UI shows stock - 1 instantly
//   2. The API call runs asynchronously
//   3a. If success: realStock updates from the server, optimistic state merges
//   3b. If failure (sold out, network error): React REVERTS to realStock automatically
//
// Without useOptimistic, the user clicks "Buy Now," the button goes grey,
// a spinner appears for 500ms, then either "Order placed" or "Sold out" appears.
// With useOptimistic, the stock counter drops instantly on click — even if the
// order fails, it reverts. This is exactly how Amazon's "Buy Now" works.

import {
  useState,
  useOptimistic,
  useTransition,
  useEffect,
  useRef,
} from "react";
import { useParams, useNavigate } from "react-router-dom";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { Client as StompClient } from "@stomp/stompjs";
import SockJS from "sockjs-client";
import { Zap, Clock, Package, ShieldCheck } from "lucide-react";
import { apiClient, getErrorMessage } from "@/api/client";
import { useAuthStore } from "@/stores/authStore";
import { LoadingSpinner } from "@/components/LoadingSpinner";
import { withSpan } from "@/instrumentation";
import { logger } from "@/logger";

interface InventoryUpdate {
  productId: string;
  availableStock: number;
  reservedStock: number;
  timestamp: string;
}

export default function FlashSalePage() {
  const { id: productId } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { isAuthenticated, userId } = useAuthStore();

  // Real stock from the server — updated via WebSocket pushes.
  const [realStock, setRealStock] = useState<number | null>(null);
  const [timeLeft, setTimeLeft] = useState<number | null>(null);
  const [orderSuccess, setOrderSuccess] = useState(false);
  const [orderError, setOrderError] = useState<string | null>(null);
  const stompClientRef = useRef<StompClient | null>(null);

  // ─── useOptimistic ────────────────────────────────────────────────
  // optimisticStock is what we SHOW the user.
  // realStock is the source of truth (comes from WebSocket).
  //
  // The second argument is the reducer: (currentState, action) => nextState.
  // Here the "action" is the quantity being purchased (always 1 in this UI).
  // React keeps optimisticStock in sync with realStock after each render cycle
  // unless there's a pending optimistic update in flight.
  const [optimisticStock, setOptimisticStock] = useOptimistic(
    realStock ?? 0,
    (currentStock: number, purchased: number) => currentStock - purchased,
  );

  // ─── useTransition for countdown ─────────────────────────────────
  // The countdown timer updates every second. Without useTransition,
  // each tick triggers a synchronous re-render of the entire page.
  // With useTransition, the countdown update is marked non-urgent:
  // if the user is mid-interaction (click, focus), the tick defers
  // until the interaction completes.
  const [, startCountdownTransition] = useTransition();

  // ─── Product Data ─────────────────────────────────────────────────
  const { data: product, isLoading } = useQuery({
    queryKey: ["product", productId],
    queryFn: async () => {
      const { data, error } = await apiClient.GET("/api/v1/products/{id}", {
        params: { path: { id: productId! } },
      });
      if (error) throw error;
      return data;
    },
    enabled: !!productId,
  });

  // ─── WebSocket Inventory Subscription ────────────────────────────
  // The STOMP client subscribes to /topic/inventory/{productId}.
  // inventory-service broadcasts to this topic on every stock change
  // (from Chapter 6's InventoryService WebSocket broadcast).
  //
  // Why WebSocket instead of polling for inventory?
  // During a flash sale, stock changes 10–100 times per second.
  // Polling at 1s intervals means up to 1 second of stale stock data.
  // With WebSocket, the update arrives within ~50ms of the DB change.
  // At 1,000 concurrent users polling every 1s = 1,000 req/s on the server.
  // At 1,000 concurrent WebSocket connections = ~1 req/s (subscription messages).
  useEffect(() => {
    if (!productId) return;

    const client = new StompClient({
      // SockJS provides a fallback transport for environments blocking WebSocket.
      // The URL matches the WebSocketConfig endpoint registered in inventory-service.
      webSocketFactory: () => new SockJS("/ws"),
      reconnectDelay: 5000, // Reconnect after 5s if connection drops
      heartbeatIncoming: 4000, // Server sends heartbeat every 4s
      heartbeatOutgoing: 4000, // Client sends heartbeat every 4s

      onConnect: () => {
        logger.info("WebSocket connected for flash sale", { productId });

        client.subscribe(`/topic/inventory/${productId}`, (message) => {
          try {
            const update = JSON.parse(message.body) as InventoryUpdate;
            logger.debug("Inventory update received", {
              productId,
              stock: update.availableStock,
            });
            // Update realStock — useOptimistic will reconcile optimisticStock
            // with this new value after the current render cycle.
            setRealStock(update.availableStock);
          } catch (err) {
            logger.error("Failed to parse inventory WebSocket message", {
              error: String(err),
            });
          }
        });
      },

      onDisconnect: () => {
        logger.warn("WebSocket disconnected", { productId });
      },

      onStompError: (frame) => {
        logger.error("STOMP protocol error", { body: frame.body });
      },
    });

    client.activate();
    stompClientRef.current = client;

    // Cleanup: deactivate the STOMP client when the component unmounts.
    // Without cleanup, navigating away from the flash sale page leaves
    // an open WebSocket connection and a running subscription — a resource leak
    // that accumulates with each navigation to/from the page.
    return () => {
      client.deactivate();
      stompClientRef.current = null;
    };
  }, [productId]);

  // ─── Countdown Timer ──────────────────────────────────────────────
  useEffect(() => {
    if (!product?.flashSaleEndTime) return;

    const endTime = new Date(product.flashSaleEndTime).getTime();

    const tick = () => {
      const remaining = Math.max(0, Math.floor((endTime - Date.now()) / 1000));
      // startTransition marks the countdown update as non-urgent.
      // If the user is clicking "Buy Now," React finishes processing the click
      // event before updating the countdown — the click never feels laggy.
      startCountdownTransition(() => setTimeLeft(remaining));
      if (remaining === 0) clearInterval(interval);
    };

    tick();
    const interval = setInterval(tick, 1000);
    return () => clearInterval(interval);
  }, [product?.flashSaleEndTime]);

  // ─── Order Mutation ───────────────────────────────────────────────
  const orderMutation = useMutation({
    mutationFn: async (idempotencyKey: string) => {
      const { data, error } = await apiClient.POST("/api/v1/orders", {
        headers: {
          // Idempotency key: generated per click, not per session.
          // If the user double-clicks, the second request has the same key
          // and the order-service AOP aspect returns the cached result.
          "X-Idempotency-Key": idempotencyKey,
        },
        body: {
          productId: productId!,
          quantity: 1,
          userId: userId!,
        },
      });
      if (error) throw error;
      return data;
    },
    onSuccess: (data) => {
      logger.info("Flash sale order placed", {
        orderId: data?.orderId,
        productId,
      });
      setOrderSuccess(true);
      setOrderError(null);
      // Invalidate the orders query so the OrderHistoryPage refreshes.
      void queryClient.invalidateQueries({ queryKey: ["orders"] });
    },
    onError: (error) => {
      const msg = getErrorMessage(error);
      logger.warn("Flash sale order failed", { productId, error: msg });
      setOrderError(msg);
      // Note: useOptimistic automatically reverts optimisticStock here
      // because the mutation threw — React detects the pending optimistic
      // update was not confirmed and restores the previous state.
    },
  });

  // ─── Buy Handler ──────────────────────────────────────────────────
  async function handleBuyNow() {
    if (!isAuthenticated) {
      navigate("/login", { state: { from: `/flash-sale/${productId}` } });
      return;
    }

    if (optimisticStock <= 0) return;

    const idempotencyKey = crypto.randomUUID();

    await withSpan(
      "flash-sale-purchase",
      { productId: productId!, userId: userId! },
      async () => {
        // STEP 1: Optimistic update — runs SYNCHRONOUSLY before the API call.
        // The UI shows stock - 1 immediately. If the purchase fails,
        // React reverts this automatically in onError above.
        setOptimisticStock(1);

        // STEP 2: Actual API call — runs asynchronously.
        await orderMutation.mutateAsync(idempotencyKey);
      },
    );
  }

  // ─── Helpers ──────────────────────────────────────────────────────
  function formatTimeLeft(seconds: number): string {
    const h = Math.floor(seconds / 3600);
    const m = Math.floor((seconds % 3600) / 60);
    const s = seconds % 60;
    if (h > 0) return `${h}h ${m}m ${s}s`;
    if (m > 0) return `${m}m ${s}s`;
    return `${s}s`;
  }

  const saleEnded = timeLeft === 0;
  const soldOut = optimisticStock <= 0;
  const canBuy =
    !saleEnded && !soldOut && !orderMutation.isPending && !orderSuccess;

  if (isLoading || realStock === null) return <LoadingSpinner />;

  return (
    <div className="max-w-2xl mx-auto">
      <div className="rounded-2xl border border-orange-200 dark:border-orange-800 bg-white dark:bg-gray-800 overflow-hidden shadow-xl">
        {product?.imageUrl && (
          <img
            src={product.imageUrl}
            alt={product.name}
            className="h-64 w-full object-cover"
          />
        )}

        <div className="p-6">
          {/* Flash Sale Badge */}
          <div className="flex items-center gap-2 mb-4">
            <span className="inline-flex items-center gap-1.5 rounded-full bg-orange-600 px-3 py-1 text-sm font-semibold text-white">
              <Zap className="h-4 w-4" />
              FLASH SALE
            </span>
            {timeLeft !== null && timeLeft > 0 && (
              <span className="inline-flex items-center gap-1.5 rounded-full border border-orange-300 bg-orange-50 dark:bg-orange-900/20 px-3 py-1 text-sm font-medium text-orange-700 dark:text-orange-300">
                <Clock className="h-4 w-4" />
                {formatTimeLeft(timeLeft)} remaining
              </span>
            )}
          </div>

          <h1 className="text-2xl font-bold mb-2">{product?.name}</h1>
          <p className="text-3xl font-bold text-orange-600 mb-4">
            ${product?.flashSalePrice?.toFixed(2) ?? product?.price.toFixed(2)}
          </p>

          {/* Live Stock Counter */}
          {/* optimisticStock updates instantly on click, reverting on error.
              The color transitions give instant visual feedback on scarcity. */}
          <div className="flex items-center gap-2 mb-6">
            <Package className="h-5 w-5 text-gray-400" />
            <span
              className={`font-semibold transition-colors duration-300 ${
                optimisticStock > 10
                  ? "text-green-600 dark:text-green-400"
                  : optimisticStock > 3
                    ? "text-yellow-600 dark:text-yellow-400"
                    : optimisticStock > 0
                      ? "text-red-600 dark:text-red-400 animate-pulse"
                      : "text-gray-400"
              }`}
            >
              {soldOut ? "Sold Out" : `${optimisticStock} left in stock`}
            </span>
          </div>

          {/* Success State */}
          {orderSuccess && (
            <div className="mb-4 flex items-center gap-2 rounded-lg bg-green-50 dark:bg-green-900/20 border border-green-200 dark:border-green-800 px-4 py-3 text-green-700 dark:text-green-300">
              <ShieldCheck className="h-5 w-5" />
              <span className="font-medium">Order placed successfully!</span>
            </div>
          )}

          {/* Error State */}
          {orderError && (
            <div className="mb-4 rounded-lg bg-red-50 dark:bg-red-900/20 border border-red-200 dark:border-red-800 px-4 py-3 text-sm text-red-700 dark:text-red-300">
              {orderError}
            </div>
          )}

          {/* Buy Button */}
          <button
            onClick={() => void handleBuyNow()}
            disabled={!canBuy}
            className={`w-full rounded-xl px-6 py-4 text-lg font-bold transition-all duration-200
              ${
                canBuy
                  ? "bg-orange-600 text-white hover:bg-orange-700 active:scale-95 shadow-lg shadow-orange-200 dark:shadow-orange-900/30"
                  : "bg-gray-200 dark:bg-gray-700 text-gray-400 cursor-not-allowed"
              }`}
          >
            {orderMutation.isPending
              ? "Placing Order…"
              : orderSuccess
                ? "✓ Order Placed"
                : saleEnded
                  ? "Sale Ended"
                  : soldOut
                    ? "Sold Out"
                    : "Buy Now — 1 Click"}
          </button>

          {!isAuthenticated && (
            <p className="mt-3 text-center text-sm text-gray-500">
              You'll be asked to sign in before purchasing
            </p>
          )}
        </div>
      </div>
    </div>
  );
}
