// src/App.tsx
import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom'
import { lazy, Suspense } from 'react'
import { useAuthStore } from '@/stores/authStore'
import { LoadingSpinner } from '@/components/LoadingSpinner'

const LoginPage     = lazy(() => import('@/pages/LoginPage'))
const DashboardPage = lazy(() => import('@/pages/DashboardPage'))

function AdminRoute({ children }: { children: React.ReactNode }) {
  const { isAuthenticated, role } = useAuthStore()
  if (!isAuthenticated || role !== 'ADMIN') {
    return <Navigate to="/login" replace />
  }
  return <>{children}</>
}

export default function App() {
  return (
    <BrowserRouter>
      <Suspense fallback={<LoadingSpinner fullScreen />}>
        <div className="min-h-screen bg-gray-950 text-gray-100">
          <Routes>
            <Route path="/login" element={<LoginPage />} />
            <Route
              path="/*"
              element={
                <AdminRoute>
                  <div className="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8 py-8">
                    <DashboardPage />
                  </div>
                </AdminRoute>
              }
            />
          </Routes>
        </div>
      </Suspense>
    </BrowserRouter>
  )
}