// src/test/stores/cartStore.test.ts
import { describe, it, expect, beforeEach } from "vitest";
import { useCartStore } from "@/stores/cartStore";

describe("cartStore", () => {
  beforeEach(() => {
    // Reset store state between tests.
    // Zustand stores persist state across test runs in the same process
    // unless explicitly reset. This is the most common source of flaky
    // Zustand store tests.
    useCartStore.setState({ items: [], totalItems: 0, totalPrice: 0 });
  });

  it("adds a new item to an empty cart", () => {
    const { addItem } = useCartStore.getState();
    addItem({ productId: "p1", productName: "Widget", price: 10.0 });

    const { items, totalItems, totalPrice } = useCartStore.getState();
    expect(items).toHaveLength(1);
    expect(items[0]?.quantity).toBe(1);
    expect(totalItems).toBe(1);
    expect(totalPrice).toBe(10.0);
  });

  it("increments quantity when same product is added twice", () => {
    const { addItem } = useCartStore.getState();
    addItem({ productId: "p1", productName: "Widget", price: 10.0 });
    addItem({ productId: "p1", productName: "Widget", price: 10.0 });

    const { items, totalItems, totalPrice } = useCartStore.getState();
    expect(items).toHaveLength(1);
    expect(items[0]?.quantity).toBe(2);
    expect(totalItems).toBe(2);
    expect(totalPrice).toBe(20.0);
  });

  it("removes an item completely", () => {
    const { addItem, removeItem } = useCartStore.getState();
    addItem({ productId: "p1", productName: "Widget", price: 10.0 });
    addItem({ productId: "p2", productName: "Gadget", price: 5.0 });
    removeItem("p1");

    const { items } = useCartStore.getState();
    expect(items).toHaveLength(1);
    expect(items[0]?.productId).toBe("p2");
  });

  it("removes item when quantity is set to 0", () => {
    const { addItem, updateQuantity } = useCartStore.getState();
    addItem({ productId: "p1", productName: "Widget", price: 10.0 });
    updateQuantity("p1", 0);

    expect(useCartStore.getState().items).toHaveLength(0);
  });

  it("clears all items", () => {
    const { addItem, clearCart } = useCartStore.getState();
    addItem({ productId: "p1", productName: "Widget", price: 10.0 });
    addItem({ productId: "p2", productName: "Gadget", price: 5.0 });
    clearCart();

    const state = useCartStore.getState();
    expect(state.items).toHaveLength(0);
    expect(state.totalItems).toBe(0);
    expect(state.totalPrice).toBe(0);
  });
});
