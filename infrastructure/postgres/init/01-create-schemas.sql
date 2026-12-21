CREATE SCHEMA orders AUTHORIZATION orders_migrator;
CREATE SCHEMA inventory AUTHORIZATION inventory_migrator;
CREATE SCHEMA notifications AUTHORIZATION notifications_migrator;

GRANT USAGE ON SCHEMA orders TO orders_app;
GRANT USAGE ON SCHEMA inventory TO inventory_app;
GRANT USAGE ON SCHEMA notifications TO notifications_app;

ALTER DEFAULT PRIVILEGES FOR ROLE orders_migrator IN SCHEMA orders
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO orders_app;
ALTER DEFAULT PRIVILEGES FOR ROLE inventory_migrator IN SCHEMA inventory
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO inventory_app;
ALTER DEFAULT PRIVILEGES FOR ROLE notifications_migrator IN SCHEMA notifications
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO notifications_app;

ALTER DEFAULT PRIVILEGES FOR ROLE orders_migrator IN SCHEMA orders
    GRANT USAGE, SELECT ON SEQUENCES TO orders_app;
ALTER DEFAULT PRIVILEGES FOR ROLE inventory_migrator IN SCHEMA inventory
    GRANT USAGE, SELECT ON SEQUENCES TO inventory_app;
ALTER DEFAULT PRIVILEGES FOR ROLE notifications_migrator IN SCHEMA notifications
    GRANT USAGE, SELECT ON SEQUENCES TO notifications_app;
