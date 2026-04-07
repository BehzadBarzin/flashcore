// src/pages/ProductListPage.tsx
//
// React 19 useTransition:
// When a user types in the search box and you update the query state,
// React re-renders the entire product list on every keystroke.
// With 100 product cards, this is ~10ms of synchronous rendering work
// per keystroke — enough to feel laggy on mid-range mobile devices.
//
// useTransition marks the state update as "non-urgent":
//   const [isPending, startTransition] = useTransition()
//   startTransition(() => setSearchQuery(value))
//
// React renders the previous result immediately (responsive UI) and
// works on the new result in the background without blocking the browser's
// input handling. isPending is true during this background work so you
// can show a loading indicator without hiding the current content.

import { useState, useTransition } from "react";
import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import { Search, Zap } from "lucide-react";
import { apiClient } from "@/api/client";
import { useCartStore } from "@/stores/cartStore";
import { LoadingSpinner } from "@/components/LoadingSpinner";
import { withSpan } from "@/instrumentation";
import { logger } from "@/logger";

export default function ProductListPage() {
  const [searchQuery, setSearchQuery] = useState("");
  const [deferredQuery, setDeferredQuery] = useState("");
  const [isPending, startTransition] = useTransition();
  const addItem = useCartStore((s) => s.addItem);

  const { data, isLoading, error } = useQuery({
    queryKey: ["products", deferredQuery],
    queryFn: async () => {
      const { data, error } = await apiClient.GET("/api/v1/products", {
        params: {
          query: deferredQuery
            ? { search: deferredQuery, page: 0, size: 20 }
            : { page: 0, size: 20 },
        },
      });
      if (error) throw error;
      return data;
    },
    // placeholderData: while the new query is loading, show the previous
    // result instead of a loading spinner. Combined with useTransition,
    // this gives the smoothest possible search experience.
    placeholderData: (prev) => prev,
  });

  function handleSearchChange(e: React.ChangeEvent<HTMLInputElement>) {
    setSearchQuery(e.target.value);
    // Wrap the actual query update in startTransition.
    // The input field updates immediately (urgent), the product list
    // re-renders in the background (non-urgent).
    startTransition(() => {
      setDeferredQuery(e.target.value);
    });
  }

  async function handleAddToCart(product: {
    id: string;
    name: string;
    price: number;
    imageUrl?: string;
  }) {
    // withSpan creates an OTel span for this user interaction.
    // The span appears in Tempo labeled "add-to-cart" with productId attribute.
    await withSpan("add-to-cart", { productId: product.id }, async () => {
      addItem({
        productId: product.id,
        productName: product.name,
        price: product.price,
        imageUrl: product.imageUrl,
      });
      logger.info("Item added to cart", { productId: product.id });
    });
  }

  if (isLoading) return <LoadingSpinner />;
  if (error) {
    return (
      <div className="text-center py-12 text-red-600">
        Failed to load products. Please try again.
      </div>
    );
  }

  const products = data?.content ?? [];

  return (
    <div>
      <div className="mb-6 flex items-center gap-4">
        <h1 className="text-2xl font-bold">Products</h1>
        <div className="relative flex-1 max-w-md">
          <Search className="absolute left-3 top-1/2 -translate-y-1/2 h-4 w-4 text-gray-400" />
          <input
            type="search"
            placeholder="Search products…"
            value={searchQuery}
            onChange={handleSearchChange}
            className="w-full rounded-lg border border-gray-300 dark:border-gray-600 bg-white dark:bg-gray-700 pl-9 pr-4 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-orange-500"
          />
        </div>
        {/* isPending shows a subtle indicator that results are updating,
            without hiding the current results (avoids layout shift). */}
        {isPending && (
          <span className="text-sm text-gray-500 animate-pulse">
            Searching…
          </span>
        )}
      </div>

      {products.length === 0 ? (
        <p className="text-center py-12 text-gray-500">No products found.</p>
      ) : (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4 gap-6">
          {products.map((product) => (
            <div
              key={product.id}
              className="group rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 overflow-hidden shadow-sm hover:shadow-md transition-shadow"
            >
              {product.imageUrl && (
                <img
                  src={product.imageUrl}
                  alt={product.name}
                  className="h-48 w-full object-cover group-hover:scale-105 transition-transform duration-300"
                />
              )}
              <div className="p-4">
                {product.flashSaleActive && (
                  <span className="inline-flex items-center gap-1 rounded-full bg-orange-100 dark:bg-orange-900/30 px-2 py-0.5 text-xs font-medium text-orange-700 dark:text-orange-300 mb-2">
                    <Zap className="h-3 w-3" /> Flash Sale
                  </span>
                )}
                <h3 className="font-semibold text-base mb-1 line-clamp-2">
                  <Link
                    to={`/products/${product.id}`}
                    className="hover:text-orange-600"
                  >
                    {product.name}
                  </Link>
                </h3>
                <p className="text-lg font-bold text-orange-600 mb-3">
                  ${product.price.toFixed(2)}
                </p>
                <div className="flex gap-2">
                  {product.flashSaleActive ? (
                    <Link
                      to={`/flash-sale/${product.id}`}
                      className="flex-1 rounded-lg bg-orange-600 px-3 py-1.5 text-center text-sm font-medium text-white hover:bg-orange-700 transition-colors"
                    >
                      View Flash Sale
                    </Link>
                  ) : (
                    <button
                      onClick={() =>
                        void handleAddToCart({
                          id: product.id,
                          name: product.name,
                          price: product.price,
                          imageUrl: product.imageUrl ?? undefined,
                        })
                      }
                      className="flex-1 rounded-lg border border-orange-600 px-3 py-1.5 text-sm font-medium text-orange-600 hover:bg-orange-50 dark:hover:bg-orange-900/20 transition-colors"
                    >
                      Add to Cart
                    </button>
                  )}
                </div>
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
