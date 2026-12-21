#!/usr/bin/env sh
set -eu

psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set ON_ERROR_STOP=1 \
  --set orders_migrator_password="$ORDERS_MIGRATOR_PASSWORD" \
  --set orders_app_password="$ORDERS_APP_PASSWORD" \
  --set inventory_migrator_password="$INVENTORY_MIGRATOR_PASSWORD" \
  --set inventory_app_password="$INVENTORY_APP_PASSWORD" \
  --set notifications_migrator_password="$NOTIFICATIONS_MIGRATOR_PASSWORD" \
  --set notifications_app_password="$NOTIFICATIONS_APP_PASSWORD" <<'SQL'
CREATE ROLE orders_migrator LOGIN PASSWORD :'orders_migrator_password';
CREATE ROLE orders_app LOGIN PASSWORD :'orders_app_password';
CREATE ROLE inventory_migrator LOGIN PASSWORD :'inventory_migrator_password';
CREATE ROLE inventory_app LOGIN PASSWORD :'inventory_app_password';
CREATE ROLE notifications_migrator LOGIN PASSWORD :'notifications_migrator_password';
CREATE ROLE notifications_app LOGIN PASSWORD :'notifications_app_password';
SQL
