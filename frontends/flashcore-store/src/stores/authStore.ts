// src/stores/authStore.ts
//
// Why Zustand over Redux for auth state?
//
// Auth state (token, userId, role) is read far more often than it is written
// (once on login, once on logout). Redux's action → reducer → selector pipeline
// is optimized for complex state transitions. For simple read-heavy state,
// it adds ceremony without benefit.
//
// Zustand's store is a single function call that returns a hook.
// The resulting hook can be used in any component without a Provider wrapping
// the component tree. This matters for:
//   - Reading auth state in the apiClient interceptor (outside React)
//   - Reading auth state in route guards
//   - Testing components without a Redux Provider mock

import { create } from 'zustand'
import { persist, createJSONStorage } from 'zustand/middleware'

interface AuthState {
  token: string | null
  refreshToken: string | null
  userId: string | null
  role: 'CUSTOMER' | 'ADMIN' | null
  isAuthenticated: boolean
}

interface AuthActions {
  login: (token: string, refreshToken: string, userId: string, role: 'CUSTOMER' | 'ADMIN') => void
  logout: () => void
  setToken: (token: string) => void
}

// persist middleware serializes the state to sessionStorage on every write
// and rehydrates it on page load. sessionStorage is cleared when the browser
// tab is closed — this is intentional security behavior for a shopping app:
// users should not stay logged in if they close the browser.
//
// Do NOT use localStorage for auth tokens — it persists across sessions and
// is accessible to any JS on the page (XSS attack vector). sessionStorage is
// tab-scoped and cleared on close, which is the right trade-off.
export const useAuthStore = create<AuthState & AuthActions>()(
  persist(
    (set) => ({
      token: null,
      refreshToken: null,
      userId: null,
      role: null,
      isAuthenticated: false,

      login: (token, refreshToken, userId, role) =>
        set({ token, refreshToken, userId, role, isAuthenticated: true }),

      logout: () =>
        set({
          token: null,
          refreshToken: null,
          userId: null,
          role: null,
          isAuthenticated: false,
        }),

      setToken: (token) => set({ token }),
    }),
    {
      name: 'flashcore-auth',
      storage: createJSONStorage(() => sessionStorage),
      // partialize: only persist non-sensitive fields.
      // Never persist the raw token in a way that could be serialized to disk.
      // In a high-security context you'd store only the userId and role in
      // sessionStorage and always fetch a fresh token via refresh flow on load.
      // For this tutorial, persisting the token matches standard SPA patterns.
      partialize: (state) => ({
        token: state.token,
        refreshToken: state.refreshToken,
        userId: state.userId,
        role: state.role,
        isAuthenticated: state.isAuthenticated,
      }),
    }
  )
)