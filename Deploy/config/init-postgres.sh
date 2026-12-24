#!/usr/bin/env bash
# Runs once, under the official postgres entrypoint, on an empty volume.
psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres <<'SQL'
\getenv app_user APP_USER
\getenv app_db APP_DB
\getenv app_pw APP_PASSWORD
\getenv kc_pw KC_DB_PASSWORD
CREATE ROLE :"app_user" LOGIN PASSWORD :'app_pw';
CREATE DATABASE :"app_db" OWNER :"app_user";
CREATE ROLE keycloak LOGIN PASSWORD :'kc_pw';
CREATE DATABASE keycloak OWNER keycloak;
REVOKE CONNECT ON DATABASE keycloak FROM PUBLIC;
REVOKE CONNECT ON DATABASE :"app_db" FROM PUBLIC;
SQL
