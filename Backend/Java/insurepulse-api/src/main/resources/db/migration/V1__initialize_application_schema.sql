-- Flyway creates its default schema before running this migration.
-- Keep application objects private to the owner until W2 defines access roles.
REVOKE ALL ON SCHEMA insurepulse FROM PUBLIC;
COMMENT ON SCHEMA insurepulse IS 'InsurePulse application data';
