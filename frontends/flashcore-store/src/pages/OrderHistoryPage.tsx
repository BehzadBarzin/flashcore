// src/pages/OrderHistoryPage.tsx
import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import { ChevronRight, Package } from "lucide-react";
import { apiClient } from "@/api/client";
import { useAuthStore } from "@/stores/authStore";
import { LoadingSpinner } from "@/components/LoadingSpinner";

const STATUS_STYLES: Record<string, string> = {
  COMPLETED:
    "bg-green-100 dark:bg-green-900/30 text-green-700 dark:text-green-300",
  PENDING:
    "bg-yellow-100 dark:bg-yellow-900/30 text-yellow-700 dark:text-yellow-300",
  CANCELLED: "bg-red-100 dark:bg-red-900/30 text-red-700 dark:text-red-300",
  EXPIRED: "bg-gray-100 dark:bg-gray-800 text-gray-500",
};

export default function OrderHistoryPage() {
  const { userId } = useAuthStore();

  const { data, isLoading, error } = useQuery({
    queryKey: ["orders", userId],
    queryFn: async () => {
      const { data, error } = await apiClient.GET("/api/v1/orders", {
        params: { query: { userId: userId!, page: 0, size: 20 } },
      });
      if (error) throw error;
      return data;
    },
    enabled: !!userId,
  });

  if (isLoading) return <LoadingSpinner />;
  if (error) {
    return (
      <p className="text-center py-12 text-red-600">
        Failed to load order history.
      </p>
    );
  }

  const orders = data?.content ?? [];

  return (
    <div>
      <h1 className="text-2xl font-bold mb-6">Your Orders</h1>
      {orders.length === 0 ? (
        <div className="flex flex-col items-center justify-center py-24 text-gray-400">
          <Package className="h-16 w-16 mb-4" />
          <p className="text-xl font-medium">No orders yet</p>
        </div>
      ) : (
        <div className="space-y-3">
          {orders.map((order) => (
            <Link
              key={order.id}
              to={`/orders/${order.id}`}
              className="flex items-center gap-4 rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-4 hover:shadow-md transition-shadow group"
            >
              <div className="flex-1 min-w-0">
                <p className="font-semibold truncate">{order.productName}</p>
                <p className="text-sm text-gray-500">
                  {new Date(order.createdAt).toLocaleDateString()} · Qty{" "}
                  {order.quantity}
                </p>
              </div>
              <div className="text-right">
                <p className="font-bold">${order.totalPrice.toFixed(2)}</p>
                <span
                  className={`inline-block rounded-full px-2 py-0.5 text-xs font-medium ${
                    STATUS_STYLES[order.status] ?? STATUS_STYLES["PENDING"]
                  }`}
                >
                  {order.status}
                </span>
              </div>
              <ChevronRight className="h-5 w-5 text-gray-400 group-hover:text-gray-600 transition-colors" />
            </Link>
          ))}
        </div>
      )}
    </div>
  );
}
