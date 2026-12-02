package dev.trophybuddy.api;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.trophybuddy.api.library.LibrarySnapshot;
import dev.trophybuddy.api.psn.PsnClient;
import dev.trophybuddy.api.support.ApiFailure;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "TROPHY_VERIFY_WRITES", matches = "true")
class MigrationIntegrationTests {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@MockitoBean
	private PsnClient psn;

	@Test
	void makesVerifiedProfilesPublicBeforeSynchronizationAndHandlesAddressCollisions() throws Exception {
		requireTestDatabase();
		String holder = UUID.randomUUID().toString();
		jdbc.sql("INSERT INTO users(uid) VALUES (:uid)").param("uid", holder).update();
		jdbc.sql(
				"INSERT INTO psn_connections(uid, account_id, online_id, profile_id, public_slug) VALUES (:uid,:account,'OtherPlayer','reserved-player','reserved-player')")
			.param("uid", holder)
			.param("account", "900" + Long.toUnsignedString(System.nanoTime()))
			.update();
		try {
			for (String onlineId : List.of("Reserved-Player", "games")) {
				String uid = UUID.randomUUID().toString();
				String account = "900" + Long.toUnsignedString(System.nanoTime());
				try {
					when(psn.resolvePublicAccount(onlineId)).thenReturn(account);
					mvc.perform(post("/api/v1/account/psn/code").with(user(uid))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"onlineId\":\"" + onlineId + "\"}")).andExpect(status().isOk());
					String code = jdbc.sql("SELECT code FROM psn_connection_challenges WHERE uid = :uid")
						.param("uid", uid)
						.query(String.class)
						.single();
					when(psn.publicProfile(account, onlineId)).thenReturn(new PsnClient.PublicProfile(onlineId, code));
					clearConnectionCooldown(uid);
					mvc.perform(post("/api/v1/account/psn/verify").with(user(uid))).andExpect(status().isOk());
					String slug = jdbc.sql("SELECT public_slug FROM psn_connections WHERE uid = :uid")
						.param("uid", uid)
						.query(String.class)
						.single();
					org.assertj.core.api.Assertions.assertThat(slug)
						.isNotEqualTo("games")
						.isNotEqualTo("reserved-player");
					mvc.perform(get("/api/v1/profiles/" + slug))
						.andExpect(status().isOk())
						.andExpect(jsonPath("$.onlineId").value(onlineId))
						.andExpect(jsonPath("$.libraryReady").value(false))
						.andExpect(jsonPath("$.games").isEmpty())
						.andExpect(jsonPath("$.accountId").doesNotExist());
					mvc.perform(post("/api/v1/account/psn/unlink").with(user(uid))).andExpect(status().isOk());
					mvc.perform(get("/api/v1/profiles/" + slug)).andExpect(status().isNotFound());
				}
				finally {
					jdbc.sql("DELETE FROM users WHERE uid = :uid").param("uid", uid).update();
				}
			}
		}
		finally {
			jdbc.sql("DELETE FROM users WHERE uid = :uid").param("uid", holder).update();
		}
	}

	@Test
	void requiresOwnershipAndRetainsTheCodeAcrossFailedAttempts() throws Exception {
		requireTestDatabase();
		mvc.perform(get("/readyz")).andExpect(status().isOk());
		String uid = UUID.randomUUID().toString();
		String account = "900" + Long.toUnsignedString(System.nanoTime());
		jdbc.sql("INSERT INTO users(uid) VALUES (:uid)").param("uid", uid).update();
		jdbc.sql("INSERT INTO psn_profiles(account_id, online_id) VALUES (:account, 'PublicPlayer')")
			.param("account", account)
			.update();
		jdbc.sql("INSERT INTO libraries(uid, account_id, synced_at) VALUES (:uid, :account, :syncedAt)")
			.param("uid", uid)
			.param("account", account)
			.param("syncedAt", PsnClient.timestamp())
			.update();
		try {
			mvc.perform(get("/api/v1/library").with(user(uid)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.snapshot").value(org.hamcrest.Matchers.nullValue()));
			mvc.perform(post("/api/v1/library/sync").with(user(uid))).andExpect(status().isForbidden());
			when(psn.resolvePublicAccount("PublicPlayer")).thenReturn(account);

			mvc.perform(post("/api/v1/account/psn/code").with(user(uid))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"onlineId\":\"PublicPlayer\"}")).andExpect(status().isOk());
			String code = jdbc.sql("SELECT code FROM psn_connection_challenges WHERE uid = :uid")
				.param("uid", uid)
				.query(String.class)
				.single();
			org.assertj.core.api.Assertions.assertThat(code).matches("BUDDY-[A-Z]{6}");
			org.assertj.core.api.Assertions.assertThat(jdbc.sql("""
					SELECT expires_at BETWEEN now() + interval '29 minutes' AND now() + interval '31 minutes'
					FROM psn_connection_challenges WHERE uid = :uid
					""").param("uid", uid).query(Boolean.class).single()).isTrue();
			clearConnectionCooldown(uid);
			when(psn.publicProfile(account, "PublicPlayer"))
				.thenReturn(new PsnClient.PublicProfile("PublicPlayer", "x" + code));
			mvc.perform(post("/api/v1/account/psn/verify").with(user(uid)))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.error").value("psn_code_missing"));
			mvc.perform(get("/api/v1/account").with(user(uid))).andExpect(jsonPath("$.pending.code").value(code));
			mvc.perform(post("/api/v1/account/psn/verify").with(user("another-" + uid)))
				.andExpect(status().isConflict());

			clearConnectionCooldown(uid);
			jdbc.sql("UPDATE psn_connection_challenges SET expires_at = now() - interval '1 second' WHERE uid = :uid")
				.param("uid", uid)
				.update();
			mvc.perform(post("/api/v1/account/psn/verify").with(user(uid)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error").value("psn_challenge_expired"));

			clearConnectionCooldown(uid);
			mvc.perform(post("/api/v1/account/psn/code").with(user(uid))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"onlineId\":\"PublicPlayer\"}")).andExpect(status().isOk());
			String newCode = jdbc.sql("SELECT code FROM psn_connection_challenges WHERE uid = :uid")
				.param("uid", uid)
				.query(String.class)
				.single();
			when(psn.publicProfile(account, "PublicPlayer"))
				.thenReturn(new PsnClient.PublicProfile("PublicPlayer", "Welcome (" + newCode + ")"));
			clearConnectionCooldown(uid);
			mvc.perform(post("/api/v1/account/psn/verify").with(user(uid)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.psn.onlineId").value("PublicPlayer"))
				.andExpect(jsonPath("$.publicSlug").isNotEmpty())
				.andExpect(jsonPath("$.pending").value(org.hamcrest.Matchers.nullValue()));
			mvc.perform(get("/api/v1/library").with(user(uid)))
				.andExpect(jsonPath("$.snapshot.profile.accountId").value(account));
			String publicSlug = jdbc.sql("SELECT public_slug FROM psn_connections WHERE uid = :uid")
				.param("uid", uid)
				.query(String.class)
				.single();
			mvc.perform(get("/api/v1/profiles/" + publicSlug.toUpperCase(java.util.Locale.ROOT)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.onlineId").value("PublicPlayer"))
				.andExpect(jsonPath("$.accountId").doesNotExist())
				.andExpect(jsonPath("$.syncedAt").doesNotExist())
				.andExpect(jsonPath("$.games").isArray());
			mvc.perform(post("/api/v1/account/display-name").with(user(uid))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"displayName\":\"  New name  \"}")).andExpect(jsonPath("$.displayName").value("New name"));
			mvc.perform(post("/api/v1/account/psn/unlink").with(user(uid)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.psn").value(org.hamcrest.Matchers.nullValue()));
			mvc.perform(get("/api/v1/library").with(user(uid)))
				.andExpect(jsonPath("$.snapshot").value(org.hamcrest.Matchers.nullValue()));
			mvc.perform(get("/api/v1/profiles/" + publicSlug)).andExpect(status().isNotFound());
		}
		finally {
			jdbc.sql("DELETE FROM users WHERE uid = :uid").param("uid", uid).update();
			jdbc.sql("DELETE FROM psn_profiles WHERE account_id = :account").param("account", account).update();
		}
	}

	private void requireTestDatabase() {
		String database = jdbc.sql("SELECT current_database()").query(String.class).single();
		if (!database.endsWith("_spring_test")) {
			throw new IllegalStateException("Write verification requires a dedicated _spring_test database");
		}
	}

	private void clearConnectionCooldown(String uid) {
		jdbc.sql("UPDATE operation_leases SET retry_after = 0 WHERE resource = :resource")
			.param("resource", "psn-link:" + uid)
			.update();
	}

	@Test
	void importsPublishesDetailsAndPreservesTheLastGoodSnapshot() throws Exception {
		requireTestDatabase();

		String uid = UUID.randomUUID().toString();
		String account = String.valueOf(System.nanoTime()).replace("-", "");
		String set = "NPWR" + account + "_00";
		var game = new LibrarySnapshot.Game("trophy-" + set, "Migration Test Edition " + account, "PS5", null,
				List.of("PPSA12345_00"), set, "trophy2", 1, 1, 100, true, Instant.parse("2026-01-01T00:00:00Z"), null);
		String syncedAt = PsnClient.timestamp();
		var profile = new LibrarySnapshot.Profile(account, "PublicPlayer", "https://example.org/avatar.png",
				new LibrarySnapshot.Summary(10, 15, new LibrarySnapshot.Counts(0, 0, 0, 1)));
		var imported = new LibrarySnapshot(1, profile, syncedAt, List.of(game));
		var trophy = new PsnClient.Trophy(0, "default", "Winner", "Finish the game", null, "platinum", false, true,
				"2026-01-01T00:00:00Z", 10.5);
		jdbc.sql("INSERT INTO users(uid) VALUES (:uid)").param("uid", uid).update();
		jdbc.sql("INSERT INTO psn_connections(uid, account_id, online_id) VALUES (:uid, :account, 'PublicPlayer')")
			.param("uid", uid)
			.param("account", account)
			.update();
		when(psn.importLibrary(account)).thenReturn(imported).thenThrow(new ApiFailure("incomplete_psn_page"));
		when(psn.trophies(game, account)).thenReturn(new PsnClient.Observations(List.of(trophy),
				List.of(new PsnClient.Group("default", "Base Game", "https://example.com/group.png"))));
		seedGuide(game);

		mvc.perform(post("/api/v1/library/sync").with(user(uid)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.snapshot.syncedAt").value(syncedAt));
		verify(psn, never()).publicProfile(account, "PublicPlayer");
		mvc.perform(post("/api/v1/library/sync").with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"onlineId\":\"PublicPlayer\"}"))
			.andExpect(status().isTooManyRequests())
			.andExpect(header().string("Retry-After", "15"));
		mvc.perform(post("/api/v1/library/games/{id}", game.id()).with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.details.trophies[0].earned").value(true))
			.andExpect(jsonPath("$.details.trophies[0].earnedRate").value(10.5))
			.andExpect(jsonPath("$.details.trophies[0].guideEvidence").isEmpty())
			.andExpect(jsonPath("$.details.groups[0].name").value("Base Game"))
			.andExpect(jsonPath("$.details.guide.matchMethod").value("automatic"))
			.andExpect(jsonPath("$.details.guideAnalysis").value("blocked"));

		seedResource(set);
		String publicSlug = "migration-test-" + account;
		jdbc.sql("""
				INSERT INTO public_game_editions(slug, service, set_id, title, platform)
				VALUES (:slug, 'trophy2', :set, :title, 'PS5')
				""").param("slug", publicSlug).param("set", set).param("title", game.title()).update();
		mvc.perform(post("/api/v1/library/games/{id}", game.id()).with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"refresh\":false}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.details.publicGameSlug").value(publicSlug))
			.andExpect(jsonPath("$.details.groups[0].imageUrl").value("https://example.com/group.png"))
			.andExpect(jsonPath("$.details.trophies[0].resources[0].title").value("Published tip"))
			.andExpect(jsonPath("$.details.trophies[0].resources.length()").value(1));
		mvc.perform(post("/api/v1/library/games/{id}", game.id()).with(user("other-" + uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")).andExpect(status().isNotFound());

		jdbc.sql("UPDATE operation_leases SET retry_after = 0 WHERE resource = :key")
			.param("key", "library:" + uid)
			.update();
		mvc.perform(post("/api/v1/library/sync").with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"onlineId\":\"PublicPlayer\"}"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error").value("incomplete_psn_page"));
		mvc.perform(get("/api/v1/library").with(user(uid)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.snapshot.syncedAt").value(syncedAt))
			.andExpect(jsonPath("$.snapshot.profile.trophySummary.earnedTrophies.platinum").value(1));
	}

	private void seedGuide(LibrarySnapshot.Game game) {
		String digest = "0".repeat(64);
		jdbc.sql("""
				INSERT INTO guide_index_versions(digest, source_url, retrieved_at)
				VALUES (:digest, 'https://example.org/index', now()) ON CONFLICT DO NOTHING
				""").param("digest", digest).update();
		jdbc.sql("""
				INSERT INTO indexed_guides(entry_id, version_digest, content_digest, active, source,
				    source_name, title, game_name, url, attributes, external_game_ids, authors, trophy_count)
				VALUES (:id, :digest, :digest, true, 'psnprofiles', 'PSNProfiles', :title, lower(:title),
				    'https://example.org/guide', 512, '[]', '[]', 1)
				""").param("id", game.trophySetId()).param("digest", digest).param("title", game.title()).update();
	}

	private void seedResource(String set) {
		for (boolean published : List.of(true, false)) {
			jdbc.sql("""
					INSERT INTO trophy_resources(resource_id, service, set_id, trophy_id, title, source_name,
					    source_url, kind, language, contains_spoilers, published, reviewed_at)
					VALUES (:id, 'trophy2', :set, 0, :title, 'Example', 'https://example.org/tip',
					    'article', 'en', false, :published, now())
					""")
				.param("id", UUID.randomUUID().toString())
				.param("set", set)
				.param("title", published ? "Published tip" : "Draft tip")
				.param("published", published)
				.update();
		}
	}

}
