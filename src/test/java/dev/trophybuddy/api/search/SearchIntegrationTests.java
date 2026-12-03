package dev.trophybuddy.api.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "TROPHY_VERIFY_WRITES", matches = "true")
class SearchIntegrationTests {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@BeforeEach
	void requireTestDatabase() {
		assertThat(jdbc.sql("SELECT current_database()").query(String.class).single()).endsWith("_spring_test");
	}

	@Test
	void searchesGamesAnonymouslyWithExactMatchesFirstAndABoundedResponse() throws Exception {
		String query = "Search" + UUID.randomUUID().toString().substring(0, 8);
		String exact = game(query);
		game("The " + query);
		for (int index = 0; index < 7; index++) {
			game(query + " " + index);
		}
		mvc.perform(get("/api/v1/search").param("query", "  " + query.toUpperCase(java.util.Locale.ROOT) + "  "))
			.andExpect(status().isOk())
			.andExpect(header().string("Cache-Control", "no-store"))
			.andExpect(jsonPath("$.type").value("games"))
			.andExpect(jsonPath("$.items.length()").value(6))
			.andExpect(jsonPath("$.items[0].slug").value(exact))
			.andExpect(jsonPath("$.items[0].platform").value("PS5"))
			.andExpect(jsonPath("$.items[0].hasGuide").value(false));
	}

	@Test
	void findsOnlyConnectedPublicPlayersByAddressOrOnlineIdWithoutPrivateFields() throws Exception {
		String query = "player-" + UUID.randomUUID().toString().substring(0, 8);
		String uid = player("CurrentOnlineId", query);
		player(query + "Other", "custom-" + UUID.randomUUID().toString().substring(0, 8));
		player(query + "Hidden", null);
		String response = mvc.perform(get("/api/v1/search").param("query", "@" + query))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.type").value("profiles"))
			.andExpect(jsonPath("$.items.length()").value(2))
			.andExpect(jsonPath("$.items[0].profileId").value(query))
			.andExpect(jsonPath("$.items[0].onlineId").value("CurrentOnlineId"))
			.andExpect(jsonPath("$.items[0].avatarUrl").value("https://example.org/avatar.png"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(response).doesNotContain(uid, "accountId", "uid", "email", "Private Name", "Hidden");
		jdbc.sql("DELETE FROM psn_connections WHERE uid = :uid").param("uid", uid).update();
		mvc.perform(get("/api/v1/search").param("query", "@" + query))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(1));
	}

	@Test
	void treatsWildcardCharactersLiterallyAndHandlesShortOrInvalidQueries() throws Exception {
		game("Wildcard " + UUID.randomUUID());
		for (String query : new String[] { "", "a", "%_", "@", "@a", "@not/a/profile" }) {
			mvc.perform(get("/api/v1/search").param("query", query))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items").isEmpty());
		}
		mvc.perform(get("/api/v1/search").param("query", "x".repeat(121)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("invalid_search_query"));
		mvc.perform(post("/api/v1/search")).andExpect(status().isUnauthorized());
	}

	private String game(String title) {
		String id = "search-" + UUID.randomUUID();
		jdbc.sql("INSERT INTO trophy_sets(service, set_id) VALUES ('trophy2', :id)").param("id", id).update();
		jdbc.sql("""
				INSERT INTO public_game_editions(slug, service, set_id, title, platform)
				VALUES (:id, 'trophy2', :id, :title, 'PS5')
				""").param("id", id).param("title", title).update();
		return id;
	}

	private String player(String onlineId, String profileId) {
		String uid = UUID.randomUUID().toString();
		jdbc.sql("INSERT INTO users(uid, display_name) VALUES (:uid, 'Private Name')").param("uid", uid).update();
		jdbc.sql("""
				INSERT INTO psn_connections(uid, account_id, online_id, public_slug, profile_id, avatar_override)
				VALUES (:uid, :account, :online, :slug, :slug, 'https://example.org/avatar.png')
				""")
			.param("uid", uid)
			.param("account", Long.toUnsignedString(System.nanoTime()))
			.param("online", onlineId)
			.param("slug", profileId)
			.update();
		return uid;
	}

}
