-- Local development roles only. Replace passwords and provision managed secrets outside local use.
CREATE ROLE medhub_migrator
    LOGIN PASSWORD 'medhub_migrator_local'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;

-- The function owner is a non-login, narrowly privileged RLS bypass role.
-- It has column-level SELECT grants only and owns no application tables.
CREATE ROLE medhub_control_plane
    NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT BYPASSRLS;

-- A separate worker login is used only by the isolated invitation-delivery
-- worker deployment. It is not the public API runtime identity.
CREATE ROLE medhub_worker
    LOGIN PASSWORD 'medhub_worker_local'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;

CREATE ROLE medhub_app
    LOGIN PASSWORD 'medhub_app_local'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;

GRANT medhub_control_plane TO medhub_migrator;

GRANT CONNECT ON DATABASE medhub TO medhub_migrator, medhub_app, medhub_worker;
GRANT CREATE ON DATABASE medhub TO medhub_migrator;
GRANT USAGE ON SCHEMA public TO medhub_migrator;
GRANT CREATE ON SCHEMA public TO medhub_migrator WITH GRANT OPTION;
GRANT USAGE ON SCHEMA public TO medhub_app, medhub_worker, medhub_control_plane;

ALTER DEFAULT PRIVILEGES FOR ROLE medhub_migrator IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO medhub_app;

ALTER DEFAULT PRIVILEGES FOR ROLE medhub_migrator IN SCHEMA public
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO medhub_app;
