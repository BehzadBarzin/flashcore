#!/bin/sh
# config/vault/init-vault.sh
#
# This script runs once via the vault-init container after Vault becomes healthy.
# It seeds all secrets that application services need.
#
# In production, this would be replaced by:
# 1. Vault policies defined in HCL files, applied via Terraform
# 2. AppRole auth method with per-service role IDs and secret IDs
# 3. Dynamic database credentials (Vault generates a temporary DB user
#    with a short TTL, rotating it automatically — far more secure than
#    static passwords that live forever)
#
# For local dev, we use the root token for simplicity. The root token
# must NEVER be used by application services in production — only by
# administrators for initial setup.

set -e  # Exit immediately if any command fails

echo "Waiting for Vault to be ready..."
sleep 2

echo "Enabling KV secrets engine v2 at secret/..."
# KV v2 provides versioning: you can read previous versions of a secret,
# enabling secret rotation without service restarts (blue-green secret rotation).
vault secrets enable -path=secret kv-v2

echo "Seeding auth-service secrets..."
vault kv put secret/flashcore/auth \\
  jwt.secret="your-256-bit-jwt-secret-key-that-is-long-enough-for-hs256" \\
  jwt.refresh-secret="your-256-bit-refresh-secret-key-different-from-access" \\
  db.url="jdbc:postgresql://postgres-main:5432/auth_db" \\
  db.username="postgres" \\
  db.password="postgres_secret"

echo "Seeding product-service secrets..."
vault kv put secret/flashcore/product \\
  db.url="jdbc:postgresql://postgres-main:5432/product_db" \\
  db.username="postgres" \\
  db.password="postgres_secret" \\
  redis.password="redis_secret"

echo "Seeding inventory-service secrets..."
vault kv put secret/flashcore/inventory \\
  db.url="jdbc:postgresql://postgres-main:5432/inventory_db" \\
  db.username="postgres" \\
  db.password="postgres_secret" \\
  redis.password="redis_secret"

echo "Seeding order-service secrets (3 shards)..."
vault kv put secret/flashcore/order \\
  db.shard0.url="jdbc:postgresql://postgres-shard0:5432/orders_shard0" \\
  db.shard1.url="jdbc:postgresql://postgres-shard1:5432/orders_shard1" \\
  db.shard2.url="jdbc:postgresql://postgres-shard2:5432/orders_shard2" \\
  db.shard0.password="shard0_secret" \\
  db.shard1.password="shard1_secret" \\
  db.shard2.password="shard2_secret" \\
  db.username="postgres" \\
  kafka.bootstrap-servers="kafka-broker0:9092,kafka-broker1:9092,kafka-broker2:9092"

echo "Seeding notification-service secrets..."
vault kv put secret/flashcore/notification \\
  smtp.host="mailhog" \\
  smtp.port="1025" \\
  kafka.bootstrap-servers="kafka-broker0:9092,kafka-broker1:9092,kafka-broker2:9092"

echo "Seeding analytics-service secrets..."
vault kv put secret/flashcore/analytics \\
  mongodb.uri="mongodb://mongo_user:mongo_secret@mongodb:27017/analytics_db?authSource=admin" \\
  kafka.bootstrap-servers="kafka-broker0:9092,kafka-broker1:9092,kafka-broker2:9092"

echo "Seeding api-gateway secrets..."
vault kv put secret/flashcore/gateway \\
  redis.password="redis_secret" \\
  jwt.secret="your-256-bit-jwt-secret-key-that-is-long-enough-for-hs256"

echo ""
echo "✅ Vault initialization complete."
echo "   Access Vault UI: http://localhost:8200"
echo "   Root token: flashcore-root-token"
echo ""
echo "   Verify a secret with:"
echo "   vault kv get secret/flashcore/auth"