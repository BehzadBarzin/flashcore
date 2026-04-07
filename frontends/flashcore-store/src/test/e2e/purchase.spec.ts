// src/test/e2e/purchase.spec.ts
import { test, expect, Page } from "@playwright/test";

async function loginAs(page: Page, email: string, password: string) {
  await page.goto("/login");
  await page.getByLabel(/email/i).fill(email);
  await page.getByLabel(/password/i).fill(password);
  await page.getByRole("button", { name: /sign in/i }).click();
  await expect(page).toHaveURL("/");
}

test.describe("Purchase Flow", () => {
  test("user can browse products and add item to cart", async ({ page }) => {
    await loginAs(page, "customer@example.com", "password123");

    // Products should load
    await expect(
      page.getByRole("heading", { name: /products/i }),
    ).toBeVisible();
    const productCards = page.locator('[data-testid="product-card"]');
    await expect(productCards.first()).toBeVisible();

    // Add first non-flash product to cart
    const firstNonFlashProduct = page
      .locator('[data-testid="product-card"]')
      .filter({ hasNot: page.locator('[data-testid="flash-badge"]') })
      .first();

    await firstNonFlashProduct
      .getByRole("button", { name: /add to cart/i })
      .click();

    // Cart badge in nav should show 1
    await expect(page.locator('[data-testid="cart-count"]')).toHaveText("1");
  });

  test("full cart checkout flow", async ({ page }) => {
    await loginAs(page, "customer@example.com", "password123");

    // Add an item to cart
    await page.goto("/");
    await page
      .locator('[data-testid="product-card"]')
      .filter({ hasNot: page.locator('[data-testid="flash-badge"]') })
      .first()
      .getByRole("button", { name: /add to cart/i })
      .click();

    // Navigate to cart
    await page.getByRole("link", { name: /cart/i }).click();
    await expect(page).toHaveURL("/cart");

    // Verify item appears
    const cartItems = page.locator('[data-testid="cart-item"]');
    await expect(cartItems).toHaveCount(1);

    // Place order
    await page.getByRole("button", { name: /place order/i }).click();

    // Expect redirect to order history after successful checkout
    await expect(page).toHaveURL("/orders");

    // The new order should appear in the list
    const orderItems = page.locator('[data-testid="order-item"]');
    await expect(orderItems.first()).toBeVisible({ timeout: 5000 });
  });

  test("search filters products correctly", async ({ page }) => {
    await page.goto("/");
    const searchInput = page.getByPlaceholder(/search products/i);

    await searchInput.fill("Widget");

    // Wait for the debounced search to fire and results to update.
    // Playwright's waitForResponse waits for the actual API call triggered
    // by the search — more reliable than a fixed timeout.
    await page.waitForResponse(
      (resp) =>
        resp.url().includes("/api/v1/products") && resp.status() === 200,
    );

    // All visible products should contain "Widget" in their name.
    // This asserts the search is actually filtering, not just re-rendering.
    const productNames = page.locator('[data-testid="product-name"]');
    const count = await productNames.count();
    for (let i = 0; i < count; i++) {
      await expect(productNames.nth(i)).toContainText(/widget/i);
    }
  });

  test("flash sale page shows live stock and buy button", async ({ page }) => {
    await loginAs(page, "customer@example.com", "password123");

    // Find a flash sale product and navigate to its page
    await page.goto("/");
    const flashLink = page
      .locator('[data-testid="product-card"]')
      .filter({ has: page.locator('[data-testid="flash-badge"]') })
      .first()
      .getByRole("link", { name: /view flash sale/i });

    await flashLink.click();
    await expect(page.url()).toContain("/flash-sale/");

    // Buy Now button should appear once stock is loaded via WebSocket
    await expect(page.getByRole("button", { name: /buy now/i })).toBeVisible({
      timeout: 5000,
    });

    // Stock counter should be visible
    await expect(page.getByText(/left in stock|sold out/i)).toBeVisible();
  });
});
