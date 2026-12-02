ALTER TABLE psn_connections ALTER COLUMN public_slug TYPE varchar(32);
ALTER TABLE psn_connections ADD COLUMN profile_id varchar(32) UNIQUE;
ALTER TABLE psn_connections ADD COLUMN public_full_name varchar(100);
ALTER TABLE psn_connections ADD COLUMN avatar_override text;
ALTER TABLE psn_connections ADD COLUMN banner_override text;
UPDATE psn_connections SET profile_id = public_slug WHERE public_slug IS NOT NULL;
