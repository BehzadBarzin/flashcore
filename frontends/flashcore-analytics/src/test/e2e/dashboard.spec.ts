// src/test/e2e/dashboard.spec.ts
import { test, expect } from '@playwright/test'

test.describe('Analytics Dashboard', () => {

  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => sessionStorage.clear())
  })

  test('redirects unauthenticated user to login', async ({ page }) => {
    await page.goto('/')
    await expect(page).toHaveURL('/login')
    await expect(page.getByText(/FlashCore Analytics/i)).toBeVisible()
  })

  test('non-admin login is rejected', async ({ page }) => {
    await page.goto('/login')
    await page.getByLabel(/email/i).fill('customer@example.com')
    await page.getByLabel(/password/i).fill('password123')
    await page.getByRole('button', { name: /sign in/i }).click()

    await expect(page.getByText(/admin role required/i)).toBeVisible()
    // Must remain on login page
    await expect(page).toHaveURL('/login')
  })

  test('admin can login and see dashboard', async ({ page }) => {
    await page.goto('/login')
    await page.getByLabel(/email/i).fill('admin@flashcore.io')
    await page.getByLabel(/password/i).fill('admin123')
    await page.getByRole('button', { name: /sign in/i }).click()

    await expect(page).toHaveURL('/')
    await expect(page.getByRole('heading', { name: /FlashCore Analytics/i })).toBeVisible()

    // KPI cards should be present
    await expect(page.getByText(/Total Orders/i)).toBeVisible()
    await expect(page.getByText(/Total Revenue/i)).toBeVisible()
    await expect(page.getByText(/Live Feed/i)).toBeVisible()
  })

  test('orders table loads and shows rows', async ({ page }) => {
    // Login first
    await page.goto('/login')
    await page.getByLabel(/email/i).fill('admin@flashcore.io')
    await page.getByLabel(/password/i).fill('admin123')
    await page.getByRole('button', { name: /sign in/i }).click()
    await expect(page).toHaveURL('/')

    // Wait for the orders table to appear
    await expect(page.getByRole('table')).toBeVisible({ timeout: 8000 })

    // At least one row of order data should be present
    const rows = page.locator('tbody tr')
    await expect(rows.first()).toBeVisible()
  })

  test('charts lazy-load after initial render', async ({ page }) => {
    await page.goto('/login')
    await page.getByLabel(/email/i).fill('admin@flashcore.io')
    await page.getByLabel(/password/i).fill('admin123')
    await page.getByRole('button', { name: /sign in/i }).click()
    await expect(page).toHaveURL('/')

    // Charts should appear after the Recharts chunk downloads.
    // We use a generous timeout because the chunk download depends on network.
    await expect(page.getByText(/Revenue Per Snapshot/i)).toBeVisible({ timeout: 10000 })
    await expect(page.getByText(/Top Products by Revenue/i)).toBeVisible({ timeout: 10000 })
  })
})