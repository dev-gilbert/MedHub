-- Local development roles only. Replace passwords and provision managed secrets outside local use.
CREATE ROLE medhub_migrator
    LOGIN PASSWORD 'medhub_migrator_local'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;

CREATE ROLE medhub_app
    LOGIN PASSWORD 'medhub_app_local'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;

GRANT CONNECT ON DATABASE medhub TO medhub_migrator, medhub_app;
GRANT CREATE ON DATABASE medhub TO medhub_migrator;
GRANT USAGE, CREATE ON SCHEMA public TO medhub_migrator;
GRANT USAGE ON SCHEMA public TO medhub_app;

ALTER DEFAULT PRIVILEGES FOR ROLE medhub_migrator IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO medhub_app;

ALTER DEFAULT PRIVILEGES FOR ROLE medhub_migrator IN SCHEMA public
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO medhub_app;
