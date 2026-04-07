// src/test/mocks/handlers.ts
import { http, HttpResponse } from "msw";

// MSW handlers define the fake API responses for tests.
// These run at the network level — the actual fetch call is made,
// MSW intercepts it before it reaches the network, and returns
// the mocked response. This tests your actual fetch code, not a mock function.
export const handlers = [
  http.post("/api/v1/auth/login", async ({ request }) => {
    const body = (await request.json()) as { email: string; password: string };

    if (body.email === "test@example.com" && body.password === "password123") {
      return HttpResponse.json({
        token: "mock-jwt-token",
        refreshToken: "mock-refresh-token",
        userId: "user-001",
        role: "CUSTOMER",
      });
    }

    return HttpResponse.json(
      { title: "Unauthorized", detail: "Invalid credentials", status: 401 },
      { status: 401 },
    );
  }),

  http.get("/api/v1/products", () => {
    return HttpResponse.json({
      content: [
        {
          id: "p1",
          name: "Flash Widget",
          price: 19.99,
          flashSaleActive: true,
          imageUrl: null,
        },
        {
          id: "p2",
          name: "Budget Gadget",
          price: 9.99,
          flashSaleActive: false,
          imageUrl: null,
        },
      ],
      totalElements: 2,
      totalPages: 1,
      number: 0,
    });
  }),

  http.post("/api/v1/orders", async () => {
    return HttpResponse.json({
      orderId: "order-test-001",
      status: "COMPLETED",
      totalPrice: 19.99,
    });
  }),
];
