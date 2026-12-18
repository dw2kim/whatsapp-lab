# Migrations

Flyway runs these in order at startup. Each step adds its own `V<n>__<what>.sql`
(e.g. `V1__core_tables.sql`, `V2__seed.sql`) and **never edits an old one**.
