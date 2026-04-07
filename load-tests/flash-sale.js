// load-tests/flash-sale.js
//
// Run with:
//   k6 run --out influxdb=http://localhost:8086/k6 flash-sale.js
//
// The --out flag streams metrics to InfluxDB in real time.
// Grafana reads from InfluxDB to show a live dashboard during the test.
// After the test, the metrics are stored permanently — you can replay
// the exact load timeline in Grafana to correlate with backend metrics.

import http from 'k6/http'
import { check, sleep } from 'k6'
import { Trend, Rate, Counter } from 'k6/metrics'
import { SharedArray } from 'k6/data'

// Custom metrics: K6's built-in metrics (http_req_duration etc.) are useful,
// but you want business-level metrics too — how many orders actually
// completed vs how many got 409 (sold out)?
const orderDuration    = new Trend('order_duration_ms', true)
const orderSuccessRate = new Rate('order_success_rate')
const orderConflicts   = new Counter('order_conflicts_total')
const orderErrors      = new Counter('order_errors_total')

// SharedArray: load test data once and share across all VUs (Virtual Users).
// Without SharedArray, each VU loads the data independently — 50,000 VUs
// each loading a 10MB user list = 500GB of memory consumed by the test runner.
// SharedArray stores it once: 10MB regardless of VU count.
const users = new SharedArray('users', function () {
    return JSON.parse(open('./data/users.json'))
    // users.json is pre-seeded with 50,000 test user credentials.
    // Generate it with: node generate-test-users.js 50000
})

export const options = {
    // Stages define the load shape — how VUs ramp up and down.
    // This shape models a real flash sale: quiet beforehand, spike at start,
    // sustained peak, then rapid dropoff when stock is exhausted.
    stages: [
        // Warm-up: 5 minutes to 1,000 VUs
        // This lets the JVM JIT-compile hot paths and the connection
        // pool reach steady state before the real load hits.
        { duration: '5m',  target: 1_000 },
        // Flash sale start: 30 seconds to 50,000 VUs.
        // 30 seconds is intentionally aggressive — this is the "thundering herd."
        { duration: '30s', target: 50_000 },
        // Sustained peak: 2 minutes at 50,000 VUs.
        // Stock exhausts within the first 10–30 seconds; the remaining 90
        // seconds verify the system degrades gracefully (returns 409, not 500).
        { duration: '2m',  target: 50_000 },
        // Wind down: 1 minute to 0.
        // Allows in-flight requests to complete and connection pools to drain.
        { duration: '1m',  target: 0 },
    ],

    // Thresholds: the test FAILS if any threshold is breached.
    // These are your SLOs expressed as test assertions.
    thresholds: {
        // 95th percentile order placement must be under 500ms.
        // This is the latency at which users abandon flash sales.
        'order_duration_ms{status:success}': ['p(95)<500'],
        // Successful order rate must be > 0 — at least some orders completed.
        // (Most will be 409 due to sold out, but some must succeed.)
        'order_success_rate': ['rate>0'],
        // The system must not return 5xx errors for more than 1% of requests.
        // 5xx = server crash; 409 = expected business error (not counted here).
        'http_req_failed': ['rate<0.01'],
    },
}

// setup() runs once before all VUs start. Use it for auth token generation.
// The tokens are passed to each VU via the data object.
export function setup() {
    // Login all test users and collect their JWTs.
    // In practice, pre-generate tokens and store in users.json to avoid
    // hammering the auth service with 50,000 logins during setup.
    return { productId: __ENV.PRODUCT_ID ?? 'flash-product-001' }
}

// default() is the VU function — runs once per VU per iteration.
export default function (data) {
    // Each VU picks a different user from the shared array to avoid
    // all VUs using the same account (which would hit user-level rate limits).
    const user = users[__VU % users.length]

    // ─── STEP 1: Authenticate ────────────────────────────────────────
    const loginRes = http.post(
        `${__ENV.BASE_URL ?? '<http://localhost:8080>'}/api/v1/auth/login`,
        JSON.stringify({ email: user.email, password: user.password }),
        { headers: { 'Content-Type': 'application/json' } }
    )

    check(loginRes, {
        'login status 200': (r) => r.status === 200,
    })

    if (loginRes.status !== 200) {
        orderErrors.add(1)
        return
    }

    const token = loginRes.json('token')

    // ─── STEP 2: Place Flash Sale Order ──────────────────────────────
    const idempotencyKey = `${user.userId}-${Date.now()}-${Math.random()}`
    const startTime = Date.now()

    const orderRes = http.post(
        `${__ENV.BASE_URL ?? '<http://localhost:8080>'}/api/v1/orders`,
        JSON.stringify({
            productId: data.productId,
            quantity: 1,
            userId: user.userId,
        }),
        {
            headers: {
                'Content-Type': 'application/json',
                'Authorization': `Bearer ${token}`,
                'X-Idempotency-Key': idempotencyKey,
            },
            // K6 timeout: if the server doesn't respond within 10 seconds,
            // fail the request. Without this, hung connections accumulate
            // and exhaust the VU's network resources.
            timeout: '10s',
        }
    )

    const duration = Date.now() - startTime
    orderDuration.add(duration, { status: orderRes.status === 201 ? 'success' : 'failure' })

    if (orderRes.status === 201) {
        orderSuccessRate.add(1)
        check(orderRes, {
            'order has orderId':  (r) => r.json('orderId') !== undefined,
            'order is COMPLETED': (r) => r.json('status') === 'COMPLETED',
        })
    } else if (orderRes.status === 409) {
        // 409 is expected — stock exhausted. Not a failure, a business outcome.
        orderConflicts.add(1)
        orderSuccessRate.add(0)
    } else if (orderRes.status === 429) {
        // 429 Too Many Requests — rate limiter fired. Sleep and retry.
        // This is expected behavior, not an error.
        sleep(1)
        orderSuccessRate.add(0)
    } else {
        // Anything else (5xx, unexpected 4xx) is a genuine error.
        orderErrors.add(1)
        orderSuccessRate.add(0)
        console.error(`Unexpected status ${orderRes.status}: ${orderRes.body}`)
    }

    // Small think-time between iterations.
    // Without this, VUs hammer the server as fast as possible, which is
    // unrealistic (real users have processing time between clicks) and
    // consumes K6 VU resources faster than necessary.
    // 0.1s think-time at 50,000 VUs = 500,000 req/s ceiling — plenty for
    // stress testing without exhausting K6's own thread budget.
    sleep(0.1)
}

// teardown() runs once after all VUs complete.
// Use it to clean up test data or print a summary.
export function teardown(data) {
    console.log(`Load test complete. Product tested: ${data.productId}`)
}