// load-tests/flash-sale-scenarios.js
import http from 'k6/http'
import { check, sleep } from 'k6'

export const options = {
    scenarios: {
        // Scenario 1: Buyers — trying to purchase during the flash sale
        buyers: {
            executor: 'ramping-vus',
            startVUs: 0,
            stages: [
                { duration: '30s', target: 40_000 },
                { duration: '2m',  target: 40_000 },
                { duration: '30s', target: 0 },
            ],
            gracefulRampDown: '30s',
            exec: 'buyerJourney',
        },

        // Scenario 2: Browsers — users browsing the product list
        // (not buying, but still generating load on the product endpoint)
        browsers: {
            executor: 'constant-vus',
            vus: 5_000,
            duration: '3m30s',
            exec: 'browserJourney',
        },

        // Scenario 3: Admin dashboard — analytics-service WebSocket
        // connections during peak load. Verifies the analytics pipeline
        // doesn't degrade under the combined buyer + browser load.
        adminDashboard: {
            executor: 'constant-vus',
            vus: 10,
            duration: '3m30s',
            exec: 'adminJourney',
        },
    },

    thresholds: {
        'http_req_duration{scenario:buyers}':       ['p(95)<500'],
        'http_req_duration{scenario:browsers}':     ['p(95)<200'],
        'http_req_duration{scenario:adminDashboard}': ['p(95)<1000'],
        'http_req_failed': ['rate<0.01'],
    },
}

export function buyerJourney() {
    // Full buyer flow: browse → add to cart → checkout
    const productRes = http.get(
        `${__ENV.BASE_URL}/api/v1/products/flash-product-001`
    )
    check(productRes, { 'product page 200': (r) => r.status === 200 })
    sleep(0.5) // Think time: reading the product page

    const orderRes = http.post(
        `${__ENV.BASE_URL}/api/v1/orders`,
        JSON.stringify({ productId: 'flash-product-001', quantity: 1, userId: `user-${__VU}` }),
        { headers: {
            'Content-Type': 'application/json',
            'Authorization': `Bearer ${__ENV.TEST_TOKEN}`,
            'X-Idempotency-Key': `${__VU}-${Date.now()}`,
        }}
    )
    check(orderRes, {
        'order accepted': (r) => r.status === 201 || r.status === 409,
    })
}

export function browserJourney() {
    const listRes = http.get(`${__ENV.BASE_URL}/api/v1/products?page=0&size=20`)
    check(listRes, { 'product list 200': (r) => r.status === 200 })
    sleep(2) // Browsers spend more time reading
}

export function adminJourney() {
    // Ping the analytics stats endpoint as a proxy for WebSocket load
    const statsRes = http.get(
        `${__ENV.BASE_URL}/api/v1/analytics/global-stats`,
        { headers: { 'Authorization': `Bearer ${__ENV.ADMIN_TOKEN}` }}
    )
    check(statsRes, { 'stats 200': (r) => r.status === 200 })
    sleep(5) // Dashboard polls every 5 seconds via WebSocket
}