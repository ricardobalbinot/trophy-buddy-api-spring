ALTER TABLE psn_connections ADD COLUMN public_slug varchar(16);
ALTER TABLE psn_connections ADD CONSTRAINT psn_connections_public_slug_unique UNIQUE (public_slug);
