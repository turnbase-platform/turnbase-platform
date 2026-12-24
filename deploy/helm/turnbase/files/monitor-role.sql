-- The role the PostgreSQL exporter logs in with: it reads the server's statistics and no table
-- (secrets-and-configuration.md §4). Run by the owner on every start of the monitoring stack, so it also works
-- for a database that existed before, and a changed password takes effect. Used by Compose and the chart.
\set ON_ERROR_STOP on
\getenv monitor_password TURNBASE_DB_MONITOR_PASSWORD

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;
SELECT 'CREATE ROLE turnbase_monitor'
  WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'turnbase_monitor') \gexec
ALTER ROLE turnbase_monitor LOGIN PASSWORD :'monitor_password' CONNECTION LIMIT 5;
GRANT pg_monitor TO turnbase_monitor;
