// src/stores/authStore.ts
//
// The analytics auth store is nearly identical to the store store's version,
// but role enforcement is stricter: only ADMIN role should ever be set here.
// If a CUSTOMER token reaches this app (e.g., someone pastes a customer JWT
// into the admin dashboard URL), the ProtectedRoute rejects them at the
// React Router level before any API calls are made.
import { create } from 'zustand'
import { persist, createJSONStorage } from 'zustand/middleware'

interface AuthState {
  token: string | null
  userId: string | null
  role: 'ADMIN' | null
  isAuthenticated: boolean
}

interface AuthActions {
  login: (token: string, userId: string) => void
  logout: () => void
}

export const useAuthStore = create<AuthState & AuthActions>()(
  persist(
    (set) => ({
      token: null,
      userId: null,
      role: null,
      isAuthenticated: false,

      login: (token, userId) =>
        set({ token, userId, role: 'ADMIN', isAuthenticated: true }),

      logout: () =>
        set({ token: null, userId: null, role: null, isAuthenticated: false }),
    }),
    {
      name: 'flashcore-analytics-auth',
      storage: createJSONStorage(() => sessionStorage),
    }
  )
)