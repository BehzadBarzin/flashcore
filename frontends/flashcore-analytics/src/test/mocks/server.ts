// src/test/mocks/server.ts
import { setupServer } from 'msw/node'
import { http, HttpResponse } from 'msw'

export const server = setupServer(
  http.post('/api/v1/auth/login', async ({ request }) => {
    const body = await request.json() as { email: string; password: string }
    if (body.email === 'admin@flashcore.io' && body.password === 'admin123') {
      return HttpResponse.json({
        token: 'mock-admin-token',
        userId: 'admin-001',
        role: 'ADMIN',
      })
    }
    return HttpResponse.json({ detail: 'Invalid credentials', status: 401 }, { status: 401 })
  }),

  http.get('/api/v1/admin/orders', () => {
    return HttpResponse.json({
      content: [
        { id: 'o1', productName: 'Flash Widget', userId: 'u1', quantity: 1,
          totalPrice: 19.99, status: 'COMPLETED', createdAt: new Date().toISOString() },
        { id: 'o2', productName: 'Budget Gadget', userId: 'u2', quantity: 2,
          totalPrice: 39.98, status: 'PENDING', createdAt: new Date().toISOString() },
      ],
      totalElements: 2,
      totalPages: 1,
      number: 0,
      last: true,
    })
  })
)