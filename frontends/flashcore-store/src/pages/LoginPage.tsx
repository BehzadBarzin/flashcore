// src/pages/LoginPage.tsx
//
// React 19 useActionState:
// Before useActionState, form submission required:
//   const [isLoading, setIsLoading] = useState(false)
//   const [error, setError] = useState<string | null>(null)
//   const handleSubmit = async (e) => { e.preventDefault(); setIsLoading(true); ... }
//
// useActionState collapses this into a single hook:
//   const [state, action, isPending] = useActionState(submitFn, initialState)
// - state: the return value of submitFn (your error/success data)
// - action: the function to pass to <form action={...}>
// - isPending: true while submitFn is executing (replaces isLoading state)
//
// This eliminates the common bug of forgetting to setIsLoading(false) in
// catch blocks, leaving the button permanently disabled after an error.

import { useActionState, useEffect } from "react";
import { Link, useNavigate, useLocation } from "react-router-dom";
import { z } from "zod";
import { apiClient, getErrorMessage } from "@/api/client";
import { useAuthStore } from "@/stores/authStore";
import { logger } from "@/logger";

const loginSchema = z.object({
  email: z.string().email("Enter a valid email"),
  password: z.string().min(1, "Password is required"),
});

interface LoginState {
  error: string | null;
  success: boolean;
}

export default function LoginPage() {
  const { login } = useAuthStore();
  const navigate = useNavigate();
  const location = useLocation();
  const from = (location.state as { from?: string })?.from ?? "/";

  // useActionState takes:
  //   1. An async function that receives (previousState, formData)
  //   2. The initial state
  // It returns [currentState, formAction, isPending].
  //
  // formData is the browser's native FormData — no controlled inputs needed.
  // This works with progressive enhancement: the form functions even with JS disabled.
  const [state, formAction, isPending] = useActionState(
    async (_prev: LoginState, formData: FormData): Promise<LoginState> => {
      const raw = {
        email: formData.get("email") as string,
        password: formData.get("password") as string,
      };

      const parsed = loginSchema.safeParse(raw);
      if (!parsed.success) {
        return {
          error: parsed.error.errors[0]?.message ?? "Validation failed",
          success: false,
        };
      }

      const { data, error } = await apiClient.POST("/api/v1/auth/login", {
        body: parsed.data,
      });

      if (error || !data) {
        logger.warn("Login failed", { email: parsed.data.email });
        return { error: getErrorMessage(error), success: false };
      }

      logger.info("Login successful", { userId: data.userId });
      login(data.token, data.refreshToken, data.userId, data.role);
      return { error: null, success: true };
    },
    { error: null, success: false },
  );

  useEffect(() => {
    if (state.success) {
      navigate(from, { replace: true });
    }
  }, [state.success, navigate, from]);

  return (
    <div className="flex min-h-[calc(100vh-4rem)] items-center justify-center">
      <div className="w-full max-w-md rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-8 shadow-lg">
        <h1 className="mb-6 text-2xl font-bold">Sign in to FlashCore</h1>

        {state.error && (
          <div className="mb-4 rounded-lg bg-red-50 dark:bg-red-900/20 border border-red-200 dark:border-red-800 px-4 py-3 text-sm text-red-700 dark:text-red-300">
            {state.error}
          </div>
        )}

        {/* form action={formAction}: React 19 connects <form> directly to the
            useActionState action. No onSubmit handler needed.
            The browser's native form submission is intercepted by React. */}
        <form action={formAction} className="space-y-4">
          <div>
            <label htmlFor="email" className="block text-sm font-medium mb-1">
              Email
            </label>
            <input
              id="email"
              name="email"
              type="email"
              autoComplete="email"
              required
              className="w-full rounded-lg border border-gray-300 dark:border-gray-600 bg-white dark:bg-gray-700 px-3 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-orange-500"
            />
          </div>
          <div>
            <label
              htmlFor="password"
              className="block text-sm font-medium mb-1"
            >
              Password
            </label>
            <input
              id="password"
              name="password"
              type="password"
              autoComplete="current-password"
              required
              className="w-full rounded-lg border border-gray-300 dark:border-gray-600 bg-white dark:bg-gray-700 px-3 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-orange-500"
            />
          </div>
          <button
            type="submit"
            disabled={isPending}
            className="w-full rounded-lg bg-orange-600 px-4 py-2 text-sm font-semibold text-white hover:bg-orange-700 disabled:opacity-50 disabled:cursor-not-allowed transition-colors"
          >
            {isPending ? "Signing in…" : "Sign in"}
          </button>
        </form>

        <p className="mt-4 text-center text-sm text-gray-500">
          No account?{" "}
          <Link
            to="/register"
            className="text-orange-600 hover:underline font-medium"
          >
            Create one
          </Link>
        </p>
      </div>
    </div>
  );
}
