-- config/postgres/init-main.sql
-- Runs once on first container creation via docker-entrypoint-initdb.d/
--
-- Why CREATE DATABASE instead of using POSTGRES_DB for all three?
-- POSTGRES_DB creates exactly one database. Our services need schema isolation
-- (product_db and auth_db should never share tables), but connection overhead
-- of three separate PostgreSQL instances is unnecessary for non-order workloads.

CREATE DATABASE auth_db;
CREATE DATABASE product_db;
CREATE DATABASE inventory_db;

-- Grant the postgres user full access to all three databases.
-- In production, each service would have its own DB user with CONNECT + USAGE
-- only on its own database (principle of least privilege).
GRANT ALL PRIVILEGES ON DATABASE auth_db TO postgres;
GRANT ALL PRIVILEGES ON DATABASE product_db TO postgres;
GRANT ALL PRIVILEGES ON DATABASE inventory_db TO postgres;