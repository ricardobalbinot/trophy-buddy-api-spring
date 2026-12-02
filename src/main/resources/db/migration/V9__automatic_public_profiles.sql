-- Verified connections are public immediately, including connections created before this policy.
DO $$
DECLARE connection RECORD; candidate TEXT; base TEXT; suffix INTEGER;
BEGIN
  FOR connection IN SELECT uid, online_id, profile_id, public_slug FROM psn_connections ORDER BY verified_at, uid LOOP
    base := coalesce(connection.profile_id, connection.public_slug, lower(connection.online_id));
    IF base !~ '^[a-z][a-z0-9_-]{2,31}$' OR base IN ('api','games','library','profile','terms','policy','trophies','images','login','welcome') THEN
      base := 'player';
    END IF;
    candidate := base;
    suffix := 0;
    WHILE EXISTS (SELECT 1 FROM psn_connections WHERE uid <> connection.uid AND (profile_id = candidate OR public_slug = candidate)) LOOP
      suffix := suffix + 1;
      candidate := left(base, 20) || '-' || suffix;
    END LOOP;
    UPDATE psn_connections SET profile_id = candidate, public_slug = candidate WHERE uid = connection.uid;
  END LOOP;
END $$;
