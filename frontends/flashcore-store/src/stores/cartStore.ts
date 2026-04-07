// src/stores/cartStore.ts
import { create } from 'zustand'
import { persist, createJSONStorage } from 'zustand/middleware'

export interface CartItem {
  productId: string
  productName: string
  price: number
  quantity: number
  imageUrl?: string
}

interface CartState {
  items: CartItem[]
  totalItems: number
  totalPrice: number
}

interface CartActions {
  addItem: (item: Omit<CartItem, 'quantity'>) => void
  removeItem: (productId: string) => void
  updateQuantity: (productId: string, quantity: number) => void
  clearCart: () => void
}

function computeTotals(items: CartItem[]) {
  return {
    totalItems: items.reduce((sum, i) => sum + i.quantity, 0),
    totalPrice: items.reduce((sum, i) => sum + i.price * i.quantity, 0),
  }
}

export const useCartStore = create<CartState & CartActions>()(
  persist(
    (set) => ({
      items: [],
      totalItems: 0,
      totalPrice: 0,

      addItem: (newItem) =>
        set((state) => {
          const existing = state.items.find(
            (i) => i.productId === newItem.productId
          )
          const updatedItems = existing
            ? state.items.map((i) =>
                i.productId === newItem.productId
                  ? { ...i, quantity: i.quantity + 1 }
                  : i
              )
            : [...state.items, { ...newItem, quantity: 1 }]
          return { items: updatedItems, ...computeTotals(updatedItems) }
        }),

      removeItem: (productId) =>
        set((state) => {
          const updatedItems = state.items.filter(
            (i) => i.productId !== productId
          )
          return { items: updatedItems, ...computeTotals(updatedItems) }
        }),

      updateQuantity: (productId, quantity) =>
        set((state) => {
          const updatedItems =
            quantity <= 0
              ? state.items.filter((i) => i.productId !== productId)
              : state.items.map((i) =>
                  i.productId === productId ? { ...i, quantity } : i
                )
          return { items: updatedItems, ...computeTotals(updatedItems) }
        }),

      clearCart: () => set({ items: [], totalItems: 0, totalPrice: 0 }),
    }),
    {
      name: 'flashcore-cart',
      // Cart state persists to localStorage — users expect the cart to survive
      // browser restarts (unlike auth tokens, cart contents are not sensitive).
      storage: createJSONStorage(() => localStorage),
    }
  )
)