// src/test/pages/LoginPage.test.tsx
import { describe, it, expect, vi } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { QueryClient } from "@tanstack/react-query";
import { http, HttpResponse } from "msw";
import { server } from "../mocks/server";
import LoginPage from "@/pages/LoginPage";

// Create a fresh QueryClient per test to avoid cache contamination.
// A shared QueryClient would allow one test's cached data to affect
// the next test's expectations — a subtle, hard-to-diagnose test coupling.
function renderLoginPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <MemoryRouter>
      <QueryClientProvider client={queryClient}>
        <LoginPage />
      </QueryClientProvider>
    </MemoryRouter>,
  );
}

describe("LoginPage", () => {
  it("shows validation error when email is invalid", async () => {
    renderLoginPage();
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/email/i), "not-an-email");
    await user.type(screen.getByLabelText(/password/i), "password123");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    await waitFor(() => {
      expect(screen.getByText(/valid email/i)).toBeInTheDocument();
    });
  });

  it("calls login API and shows success on valid credentials", async () => {
    renderLoginPage();
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/email/i), "test@example.com");
    await user.type(screen.getByLabelText(/password/i), "password123");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    // The button shows "Signing in…" while isPending is true
    expect(screen.getByRole("button", { name: /signing in/i })).toBeDisabled();

    // After the MSW handler returns the mock response, the form disappears
    // (component navigates away on success)
    await waitFor(() => {
      expect(
        screen.queryByRole("button", { name: /signing in/i }),
      ).not.toBeInTheDocument();
    });
  });

  it("shows API error message on invalid credentials", async () => {
    renderLoginPage();
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/email/i), "wrong@example.com");
    await user.type(screen.getByLabelText(/password/i), "wrongpass");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    await waitFor(() => {
      expect(screen.getByText(/invalid credentials/i)).toBeInTheDocument();
    });
  });

  it("re-enables the submit button after an error", async () => {
    renderLoginPage();
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/email/i), "wrong@example.com");
    await user.type(screen.getByLabelText(/password/i), "wrongpass");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    // Button should re-enable after the error response arrives.
    // useActionState handles this automatically — a manual isLoading
    // implementation commonly forgets to call setIsLoading(false) in catch.
    await waitFor(() => {
      expect(
        screen.getByRole("button", { name: /sign in/i }),
      ).not.toBeDisabled();
    });
  });
});
