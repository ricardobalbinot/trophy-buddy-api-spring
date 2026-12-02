package dev.trophybuddy.api.library;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "TROPHY_VERIFY_WRITES", matches = "true")
class PublicProfileMigrationTests {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void upgradesExistingConnectionsWithoutLosingAddressesOrCollidingWithReservedRoutes() throws Exception {
		assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).endsWith("_spring_test");
		// The temporary table shadows the real table only within this rolled-back
		// connection.
		jdbc.execute("""
				CREATE TEMP TABLE psn_connections (
				uid text PRIMARY KEY, online_id text NOT NULL, verified_at timestamptz NOT NULL,
				public_slug varchar(16) UNIQUE) ON COMMIT DROP
				""");
		jdbc.execute("""
				INSERT INTO psn_connections VALUES
				('1', 'OriginalPlayer', '2026-01-01', 'kept'),
				('2', 'MixedCase', '2026-01-02', NULL),
				('3', 'Kept', '2026-01-03', NULL),
				('4', 'games', '2026-01-04', NULL),
				('5', 'Player', '2026-01-05', NULL),
				('6', '1invalid', '2026-01-06', NULL),
				('7', 'CustomPlayer', '2026-01-07', NULL)
				""");
		applyMigration("V8__public_profile_presentation.sql");
		jdbc.execute("UPDATE psn_connections SET profile_id = 'custom-id' WHERE uid = '7'");
		applyMigration("V9__automatic_public_profiles.sql");
		assertThat(jdbc.queryForList("SELECT public_slug FROM psn_connections ORDER BY uid", String.class))
			.containsExactly("kept", "mixedcase", "kept-1", "player", "player-1", "player-2", "custom-id");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM psn_connections WHERE profile_id = public_slug",
				Integer.class))
			.isEqualTo(7);
	}

	private void applyMigration(String name) throws Exception {
		jdbc.execute(new ClassPathResource("db/migration/" + name).getContentAsString(StandardCharsets.UTF_8));
	}

}
