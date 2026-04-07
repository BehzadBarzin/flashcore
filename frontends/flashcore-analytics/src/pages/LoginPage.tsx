// src/pages/LoginPage.tsx
// Admin-only login — enforces ADMIN role after authentication.
import { useActionState, useEffect } from 'react'
import { useNavigate } from 'react-router-dom'
import { Zap } from 'lucide-react'
import { apiClient, getErrorMessage } from '@/api/client'
import { useAuthStore } from '@/stores/authStore'
import { logger } from '@/logger'

interface LoginState { error: string | null; success: boolean }

export default function LoginPage() {
  const { login } = useAuthStore()
  const navigate = useNavigate()

  const [state, formAction, isPending] = useActionState(
    async (_prev: LoginState, formData: FormData): Promise<LoginState> => {
      const email    = formData.get('email') as string
      const password = formData.get('password') as string

      const { data, error } = await apiClient.POST('/api/v1/auth/login', {
        body: { email, password },
      })

      if (error || !data) {
        return { error: getErrorMessage(error), success: false }
      }

      if (data.role !== 'ADMIN') {
        logger.warn('Non-admin attempted analytics login', { userId: data.userId })
        return { error: 'Access denied. Admin role required.', success: false }
      }

      logger.info('Admin login successful', { userId: data.userId })
      login(data.token, data.userId)
      return { error: null, success: true }
    },
    { error: null, success: false }
  )

  useEffect(() => {
    if (state.success) navigate('/', { replace: true })
  }, [state.success, navigate])

  return (
    <div className="flex min-h-screen items-center justify-center bg-gray-900">
      <div className="w-full max-w-sm rounded-2xl border border-gray-700 bg-gray-800 p-8 shadow-2xl">
        <div className="flex items-center gap-2 justify-center mb-8">
          <Zap className="h-8 w-8 text-orange-500" />
          <span className="text-xl font-bold text-white">FlashCore Analytics</span>
        </div>

        {state.error && (
          <div className="mb-4 rounded-lg bg-red-900/30 border border-red-700 px-4 py-3 text-sm text-red-300">
            {state.error}
          </div>
        )}

        <form action={formAction} className="space-y-4">
          <div>
            <label htmlFor="email" className="block text-sm font-medium text-gray-300 mb-1">
              Admin Email
            </label>
            <input
              id="email" name="email" type="email" required autoComplete="email"
              className="w-full rounded-lg border border-gray-600 bg-gray-700 px-3 py-2 text-sm text-white placeholder-gray-400 focus:outline-none focus:ring-2 focus:ring-orange-500"
            />
          </div>
          <div>
            <label htmlFor="password" className="block text-sm font-medium text-gray-300 mb-1">
              Password
            </label>
            <input
              id="password" name="password" type="password" required
              autoComplete="current-password"
              className="w-full rounded-lg border border-gray-600 bg-gray-700 px-3 py-2 text-sm text-white placeholder-gray-400 focus:outline-none focus:ring-2 focus:ring-orange-500"
            />
          </div>
          <button
            type="submit" disabled={isPending}
            className="w-full rounded-lg bg-orange-600 px-4 py-2 text-sm font-semibold text-white hover:bg-orange-700 disabled:opacity-50 transition-colors"
          >
            {isPending ? 'Signing in…' : 'Sign in'}
          </button>
        </form>
      </div>
    </div>
  )
}