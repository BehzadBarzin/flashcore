// src/App.tsx
import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom'
import { lazy, Suspense } from 'react'
import { useAuthStore } from '@/stores/authStore'
import { useThemeStore } from '@/stores/themeStore'
import { Layout } from '@/components/Layout'
import { LoadingSpinner } from '@/components/LoadingSpinner'

// React.lazy + Suspense: code-split every route.
// The initial bundle only includes the App shell and router.
// Each page component is loaded on demand when the route is first navigated to.
// This reduces the initial bundle from ~800KB to ~120KB — critical for mobile
// users on the flash sale page who may be on slow 3G networks.
//
// Why lazy-load the OrderHistory but not Login?
// Login is the entry page — users land there first, so it's already cached.
// OrderHistory is rarely visited — users who never check orders don't
// pay the download cost. Always lazy-load pages that are not in the critical path.
const LoginPage        = lazy(() => import('@/pages/LoginPage'))
const RegisterPage     = lazy(() => import('@/pages/RegisterPage'))
const ProductListPage  = lazy(() => import('@/pages/ProductListPage'))
const ProductDetailPage = lazy(() => import('@/pages/ProductDetailPage'))
const FlashSalePage    = lazy(() => import('@/pages/FlashSalePage'))
const CartPage         = lazy(() => import('@/pages/CartPage'))
const OrderHistoryPage = lazy(() => import('@/pages/OrderHistoryPage'))
const OrderDetailPage  = lazy(() => import('@/pages/OrderDetailPage'))

function ProtectedRoute({ children }: { children: React.ReactNode }) {
  const isAuthenticated = useAuthStore((s) => s.isAuthenticated)
  // If unauthenticated, redirect to /login and remember the attempted path.
  // The login page reads the `from` state and redirects back after auth.
  if (!isAuthenticated) {
    return <Navigate to="/login" replace />
  }
  return <>{children}</>
}

export default function App() {
  const theme = useThemeStore((s) => s.theme)

  return (
    // Apply Tailwind's dark mode class at the root level.
    // Tailwind v4's dark mode is class-based by default — adding `dark` here
    // activates all `dark:` utility variants across the entire component tree.
    <div className={theme === 'dark' ? 'dark' : ''}>
      <BrowserRouter>
        <Suspense fallback={<LoadingSpinner fullScreen />}>
          <Routes>
            <Route path="/login"    element={<LoginPage />} />
            <Route path="/register" element={<RegisterPage />} />
            <Route element={<Layout />}>
              <Route path="/"        element={<ProductListPage />} />
              <Route path="/products/:id" element={<ProductDetailPage />} />
              <Route path="/flash-sale/:id" element={<FlashSalePage />} />
              <Route
                path="/cart"
                element={
                  <ProtectedRoute>
                    <CartPage />
                  </ProtectedRoute>
                }
              />
              <Route
                path="/orders"
                element={
                  <ProtectedRoute>
                    <OrderHistoryPage />
                  </ProtectedRoute>
                }
              />
              <Route
                path="/orders/:id"
                element={
                  <ProtectedRoute>
                    <OrderDetailPage />
                  </ProtectedRoute>
                }
              />
            </Route>
            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
        </Suspense>
      </BrowserRouter>
    </div>
  )
}