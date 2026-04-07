// src/api/client.ts
import createClient, { type Middleware } from 'openapi-fetch'
import type { paths } from './schema'
import { useAuthStore } from '@/stores/authStore'

const baseClient = createClient<paths>({ baseUrl: '/api' })

const authMiddleware: Middleware = {
  async onRequest({ request }) {
    const token = useAuthStore.getState().token
    if (token) {
      request.headers.set('Authorization', `Bearer ${token}`)
    }
    return request
  },
  async onResponse({ response }) {
    if (response.status === 401) {
      useAuthStore.getState().logout()
    }
    return response
  },
}

baseClient.use(authMiddleware)
export const apiClient = baseClient

export function getErrorMessage(error: unknown): string {
  if (typeof error === 'object' && error !== null && 'detail' in error) {
    return (error as { detail: string }).detail
  }
  return error instanceof Error ? error.message : 'Unexpected error'
}