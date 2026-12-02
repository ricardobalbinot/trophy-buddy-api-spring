package dev.trophybuddy.api.library;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "TROPHY_VERIFY_WRITES", matches = "true")
class PublicProfileIntegrationTests {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Test
	void protectsPrivateFieldsSecretsAndUnlinkedProfiles() throws Exception {
		assertThat(jdbc.sql("SELECT current_database()").query(String.class).single()).endsWith("_spring_test");
		String uid = UUID.randomUUID().toString();
		String account = Long.toUnsignedString(System.nanoTime());
		String slug = "player-" + account;
		String set = "NPWR" + account + "_00";
		jdbc.sql("INSERT INTO users(uid, display_name) VALUES (:uid, 'Private name')").param("uid", uid).update();
		jdbc.sql("INSERT INTO psn_profiles(account_id, online_id) VALUES (:account, 'PublicPlayer')")
			.param("account", account)
			.update();
		jdbc.sql("INSERT INTO psn_connections(uid, account_id, online_id) VALUES (:uid, :account, 'PublicPlayer')")
			.param("uid", uid)
			.param("account", account)
			.update();
		jdbc.sql("INSERT INTO libraries(uid, account_id, synced_at) VALUES (:uid, :account, '2026-12-01T00:00:00Z')")
			.param("uid", uid)
			.param("account", account)
			.update();
		jdbc.sql(
				"INSERT INTO library_games(uid, game_id, title, platform, title_ids, trophy_set_id, trophy_service, platinum, earned, total, progress) VALUES (:uid, 'fixture-game', 'Fixture Game', 'PS5', '[]', :set, 'trophy2', true, 1, 2, 50)")
			.param("uid", uid)
			.param("set", set)
			.update();
		jdbc.sql("INSERT INTO trophy_sets(service, set_id) VALUES ('trophy2', :set)").param("set", set).update();
		jdbc.sql(
				"INSERT INTO trophy_groups(service,set_id,group_id,name,observed_at) VALUES ('trophy2',:set,'default','Base Game',now())")
			.param("set", set)
			.update();
		jdbc.sql(
				"INSERT INTO trophies(service,set_id,trophy_id,group_id,name,description,image_url,type,hidden,observed_at,global_earned_rate) VALUES ('trophy2',:set,0,'default','Earned Winner','Earned description','https://example.org/winner.png','platinum',false,now(),1.5), ('trophy2',:set,1,'default','Secret name','Secret description','https://example.org/secret.png','gold',true,now(),0.5)")
			.param("set", set)
			.update();
		String payload = "{\"version\":1,\"profile\":{\"accountId\":\"" + account + "\"},\"game\":{\"trophySetId\":\""
				+ set + "\",\"platform\":\"PS5\"}}";
		jdbc.sql("INSERT INTO game_details(uid,game_id,payload) VALUES (:uid,'fixture-game',CAST(:payload AS jsonb))")
			.param("uid", uid)
			.param("payload", payload)
			.update();
		jdbc.sql(
				"INSERT INTO profile_trophies(uid,game_id,account_id,service,set_id,trophy_id,earned,earned_at) VALUES (:uid,'fixture-game',:account,'trophy2',:set,0,true,'2026-12-01T00:00:00Z'), (:uid,'fixture-game',:account,'trophy2',:set,1,false,NULL)")
			.param("uid", uid)
			.param("account", account)
			.param("set", set)
			.update();

		mvc.perform(post("/api/v1/account/psn/profile-settings").with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"profileId\":\"" + slug
					+ "\",\"fullName\":\"Chosen public name\",\"avatarUrl\":\"https://example.org/avatar.png\",\"bannerUrl\":\"\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.publicSlug").value(slug));
		for (boolean requestedVisibility : new boolean[] { true, false }) {
			mvc.perform(post("/api/v1/account/psn/public-profile").with(user(uid))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"published\":" + requestedVisibility + "}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.publicSlug").value(slug));
		}

		String profile = mvc.perform(get("/api/v1/profiles/" + slug))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.fullName").value("Chosen public name"))
			.andExpect(jsonPath("$.platinums[0].name").value("Earned Winner"))
			.andExpect(jsonPath("$.platinums[0].imageUrl").value("https://example.org/winner.png"))
			.andExpect(jsonPath("$.rarestTrophies[0].name").value("Earned Winner"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(profile).doesNotContain(uid, account, "Private name", "Secret name");
		jdbc.sql("""
				INSERT INTO trophies(service,set_id,trophy_id,group_id,name,type,hidden,observed_at,global_earned_rate)
				VALUES ('trophy2',:set,2,'default','Later Winner','platinum',false,now(),2.0)
				""").param("set", set).update();
		jdbc.sql("""
				INSERT INTO profile_trophies(uid,game_id,account_id,service,set_id,trophy_id,earned,earned_at)
				VALUES (:uid,'fixture-game',:account,'trophy2',:set,2,true,'2026-12-01T00:00:00.001Z')
				""").param("set", set).param("uid", uid).param("account", account).update();
		mvc.perform(get("/api/v1/profiles/" + slug))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.platinums[0].name").value("Later Winner"))
			.andExpect(jsonPath("$.platinums[1].name").value("Earned Winner"));

		String game = mvc.perform(get("/api/v1/profiles/" + slug + "/games/fixture-game"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.trophies[1].name").isEmpty())
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(game).doesNotContain(uid, account, "Secret name", "Secret description", "secret.png");
		mvc.perform(get("/api/v1/profiles/" + slug + "/games/fixture-game/trophies/1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Secret name"));
		jdbc.sql("UPDATE library_games SET trophy_service = 'trophy' WHERE uid = :uid").param("uid", uid).update();
		mvc.perform(get("/api/v1/profiles/" + slug + "/games/fixture-game"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.trophyStatus").value("unavailable"))
			.andExpect(jsonPath("$.trophies").isEmpty());
		mvc.perform(get("/api/v1/profiles/" + slug))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.platinums").isEmpty());
		jdbc.sql("UPDATE library_games SET trophy_service = 'trophy2' WHERE uid = :uid").param("uid", uid).update();
		jdbc.sql("UPDATE library_games SET trophy_set_id = 'changed-set' WHERE uid = :uid").param("uid", uid).update();
		mvc.perform(get("/api/v1/profiles/" + slug + "/games/fixture-game"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.trophyStatus").value("unavailable"))
			.andExpect(jsonPath("$.trophies").isEmpty());
		jdbc.sql("UPDATE library_games SET trophy_set_id = :set WHERE uid = :uid")
			.param("set", set)
			.param("uid", uid)
			.update();
		mvc.perform(post("/api/v1/account/psn/profile-settings").with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"profileId\":\"games\"}")).andExpect(status().isUnprocessableContent());
		mvc.perform(post("/api/v1/account/psn/profile-settings").with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"profileId\":\"" + slug + "\",\"avatarUrl\":\"javascript:alert(1)\"}"))
			.andExpect(status().isUnprocessableContent());
		mvc.perform(get("/api/v1/profiles/" + slug + "/games/another-game")).andExpect(status().isNotFound());
		mvc.perform(post("/api/v1/account/psn/profile-settings").with(user(uid))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"profileId\":\"" + slug + "-new\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.publicSlug").value(slug + "-new"));
		mvc.perform(get("/api/v1/profiles/" + slug)).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/profiles/" + slug + "-new")).andExpect(status().isOk());

		mvc.perform(post("/api/v1/account/psn/unlink").with(user(uid))).andExpect(status().isOk());
		mvc.perform(get("/api/v1/profiles/" + slug + "-new/games/fixture-game")).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/profiles/" + slug + "-new/games/fixture-game/trophies/1"))
			.andExpect(status().isNotFound());
	}

	@Test
	void reservesCustomAddressesAcrossVerifiedPlayers() throws Exception {
		assertThat(jdbc.sql("SELECT current_database()").query(String.class).single()).endsWith("_spring_test");
		String first = seedPlayer("FirstPlayer");
		String second = seedPlayer("SecondPlayer");
		String slug = "shared-" + Long.toUnsignedString(System.nanoTime());
		String body = "{\"profileId\":\"" + slug + "\"}";
		mvc.perform(post("/api/v1/account/psn/profile-settings").with(user(first))
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)).andExpect(status().isOk());
		mvc.perform(get("/api/v1/profiles/" + slug))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.onlineId").value("FirstPlayer"))
			.andExpect(jsonPath("$.libraryReady").value(false))
			.andExpect(jsonPath("$.games").isEmpty())
			.andExpect(jsonPath("$.accountId").doesNotExist());
		mvc.perform(post("/api/v1/account/psn/profile-settings").with(user(second))
			.contentType(MediaType.APPLICATION_JSON)
			.content(body))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("public_profile_address_unavailable"));
	}

	private String seedPlayer(String onlineId) {
		String uid = UUID.randomUUID().toString();
		String account = Long.toUnsignedString(System.nanoTime());
		jdbc.sql("INSERT INTO users(uid) VALUES (:uid)").param("uid", uid).update();
		jdbc.sql("INSERT INTO psn_connections(uid, account_id, online_id) VALUES (:uid,:account,:online)")
			.param("uid", uid)
			.param("account", account)
			.param("online", onlineId)
			.update();
		return uid;
	}

}
