// src/test/e2e/auth.spec.ts
import { test, expect } from '@playwright/test'

// Playwright configuration (playwright.config.ts):
// baseURL: '<http://localhost:5173>' — the running Vite dev server
// All tests run against the real application stack (backend must be running).
// For CI, start the full Docker Compose cluster before running E2E tests.

test.describe('Authentication Flow', () => {

  test.beforeEach(async ({ page }) => {
    // Clear sessionStorage before each test to ensure a clean auth state.
    // Without this, a successful login in test A leaks into test B.
    await page.addInitScript(() => sessionStorage.clear())
  })

  test('user can register, login, and see order history', async ({ page }) => {
    const email = `e2e-${Date.now()}@example.com`
    const password = 'Test1234!'

    // ─── REGISTER ───────────────────────────────────────────────────
    await page.goto('/register')
    await page.getByLabel(/email/i).fill(email)
    await page.getByLabel(/^password$/i).fill(password)
    await page.getByLabel(/confirm password/i).fill(password)
    await page.getByRole('button', { name: /create account/i }).click()

    // After registration, expect redirect to login or home
    await expect(page).toHaveURL(/\\/(login|)$/)

    // ─── LOGIN ───────────────────────────────────────────────────────
    await page.goto('/login')
    await page.getByLabel(/email/i).fill(email)
    await page.getByLabel(/password/i).fill(password)
    await page.getByRole('button', { name: /sign in/i }).click()

    // Expect redirect to home after successful login
    await expect(page).toHaveURL('/')

    // Auth icon should appear in the nav (user is logged in)
    await expect(page.getByRole('link', { name: /orders/i })).toBeVisible()

    // ─── ORDER HISTORY ───────────────────────────────────────────────
    await page.getByRole('link', { name: /orders/i }).click()
    await expect(page).toHaveURL('/orders')
    // New user has no orders — expect empty state message
    await expect(page.getByText(/no orders yet/i)).toBeVisible()
  })

  test('unauthenticated user is redirected to login from cart', async ({ page }) => {
    await page.goto('/cart')
    // ProtectedRoute should redirect to /login
    await expect(page).toHaveURL('/login')
  })

  test('after logout, user cannot access protected routes', async ({ page }) => {
    // Login first
    await page.goto('/login')
    await page.getByLabel(/email/i).fill('test@example.com')
    await page.getByLabel(/password/i).fill('password123')
    await page.getByRole('button', { name: /sign in/i }).click()
    await expect(page).toHaveURL('/')

    // Logout
    await page.getByRole('button', { name: /log out/i }).click()

    // Try to access a protected route
    await page.goto('/orders')
    await expect(page).toHaveURL('/login')
  })
})