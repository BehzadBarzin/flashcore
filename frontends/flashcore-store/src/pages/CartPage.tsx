// src/pages/CartPage.tsx
import { useMutation } from "@tanstack/react-query";
import { useNavigate } from "react-router-dom";
import { Trash2, Plus, Minus, ShoppingBag } from "lucide-react";
import { useCartStore } from "@/stores/cartStore";
import { useAuthStore } from "@/stores/authStore";
import { apiClient, getErrorMessage } from "@/api/client";
import { withSpan } from "@/instrumentation";
import { logger } from "@/logger";

export default function CartPage() {
  const {
    items,
    totalPrice,
    totalItems,
    removeItem,
    updateQuantity,
    clearCart,
  } = useCartStore();
  const { userId } = useAuthStore();
  const navigate = useNavigate();

  const checkoutMutation = useMutation({
    mutationFn: async () => {
      return withSpan(
        "checkout-started",
        { itemCount: items.length, userId: userId! },
        async () => {
          const idempotencyKey = crypto.randomUUID();
          const results = await Promise.allSettled(
            items.map((item) =>
              apiClient.POST("/api/v1/orders", {
                headers: {
                  "X-Idempotency-Key": `${idempotencyKey}-${item.productId}`,
                },
                body: {
                  productId: item.productId,
                  quantity: item.quantity,
                  userId: userId!,
                },
              }),
            ),
          );

          const failures = results.filter((r) => r.status === "rejected");
          if (failures.length > 0) {
            throw new Error(`${failures.length} item(s) could not be ordered`);
          }
          return results;
        },
      );
    },
    onSuccess: () => {
      logger.info("Checkout completed", { itemCount: items.length });
      clearCart();
      navigate("/orders");
    },
    onError: (error) => {
      logger.error("Checkout failed", { error: getErrorMessage(error) });
    },
  });

  if (items.length === 0) {
    return (
      <div className="flex flex-col items-center justify-center py-24 text-gray-400">
        <ShoppingBag className="h-16 w-16 mb-4" />
        <p className="text-xl font-medium">Your cart is empty</p>
      </div>
    );
  }

  return (
    <div className="max-w-2xl mx-auto">
      <h1 className="text-2xl font-bold mb-6">
        Your Cart ({totalItems} item{totalItems !== 1 ? "s" : ""})
      </h1>

      <div className="space-y-4 mb-8">
        {items.map((item) => (
          <div
            key={item.productId}
            className="flex items-center gap-4 rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-4"
          >
            {item.imageUrl && (
              <img
                src={item.imageUrl}
                alt={item.productName}
                className="h-16 w-16 rounded-lg object-cover"
              />
            )}
            <div className="flex-1 min-w-0">
              <p className="font-semibold truncate">{item.productName}</p>
              <p className="text-sm text-gray-500">
                ${item.price.toFixed(2)} each
              </p>
            </div>
            <div className="flex items-center gap-2">
              <button
                onClick={() =>
                  updateQuantity(item.productId, item.quantity - 1)
                }
                className="rounded-full p-1 hover:bg-gray-100 dark:hover:bg-gray-700"
              >
                <Minus className="h-4 w-4" />
              </button>
              <span className="w-8 text-center font-medium">
                {item.quantity}
              </span>
              <button
                onClick={() =>
                  updateQuantity(item.productId, item.quantity + 1)
                }
                className="rounded-full p-1 hover:bg-gray-100 dark:hover:bg-gray-700"
              >
                <Plus className="h-4 w-4" />
              </button>
            </div>
            <p className="w-20 text-right font-bold">
              ${(item.price * item.quantity).toFixed(2)}
            </p>
            <button
              onClick={() => removeItem(item.productId)}
              className="rounded-full p-1 text-red-400 hover:bg-red-50 dark:hover:bg-red-900/20"
            >
              <Trash2 className="h-4 w-4" />
            </button>
          </div>
        ))}
      </div>

      <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-6">
        <div className="flex justify-between text-lg font-bold mb-6">
          <span>Total</span>
          <span>${totalPrice.toFixed(2)}</span>
        </div>

        {checkoutMutation.isError && (
          <p className="mb-4 text-sm text-red-600">
            {getErrorMessage(checkoutMutation.error)}
          </p>
        )}

        <button
          onClick={() => checkoutMutation.mutate()}
          disabled={checkoutMutation.isPending}
          className="w-full rounded-xl bg-orange-600 px-6 py-3 text-base font-bold text-white hover:bg-orange-700 disabled:opacity-50 transition-colors"
        >
          {checkoutMutation.isPending ? "Placing Orders…" : "Place Order"}
        </button>
      </div>
    </div>
  );
}
