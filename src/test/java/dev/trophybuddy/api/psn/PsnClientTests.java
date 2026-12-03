package dev.trophybuddy.api.psn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.trophybuddy.api.support.ApiFailure;
import dev.trophybuddy.api.support.ProviderHttp;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PsnClientTests {

	private static final String LEGACY = "https://us-prof.np.community.playstation.net/userProfile/v1/users/PublicPlayer/profile2?fields=onlineId%2CaccountId%2CaboutMe";

	private final PsnSession sessions = mock(PsnSession.class);

	private final ProviderHttp http = mock(ProviderHttp.class);

	private final JsonMapper json = new JsonMapper();

	private final PsnClient client = new PsnClient(sessions, http, json);

	@BeforeEach
	void configureProvider() {
		when(sessions.get()).thenReturn(new PsnSession.Token("999", "ServiceAccount", "fixture-access",
				"fixture-refresh", Long.MAX_VALUE, Long.MAX_VALUE));
		when(http.parse(anyString(), anyString())).thenAnswer(call -> json.readTree((String) call.getArgument(0)));
	}

	@Test
	void selectsTheLargestValidAvatarInsteadOfTheFirstEntry() {
		assertThat(PsnClient.avatar(json.readTree("""
				{"avatars":[
				  {"size":"s","url":"https://example.org/small.png"},
				  {"size":"xl","url":"http://static-resource.np.community.playstation.net/large.png"},
				  {"size":"m","url":"https://example.org/medium.png"}
				]}
				"""))).isEqualTo("https://static-resource.np.community.playstation.net/large.png");
	}

	@Test
	void fallsBackToValidAvatarsWithoutAcceptingUnsafeLargeImages() {
		assertThat(PsnClient.avatar(json.readTree("""
				{"avatars":[
				  {"size":"xl","url":"javascript:alert(1)"},
				  {"size":"m","url":"https://example.org/medium.png"},
				  {"size":"s","url":"https://example.org/small.png"}
				]}
				"""))).isEqualTo("https://example.org/medium.png");
		assertThat(PsnClient.avatar(json.readTree("{\"avatars\":[{\"url\":\"https://example.org/unknown.png\"}]}")))
			.isEqualTo("https://example.org/unknown.png");
		assertThat(PsnClient.avatar(json.readTree("{}"))).isNull();
	}

	@Test
	void readsVerificationBioWithOneProviderRequest() {
		respond(LEGACY, 200,
				"{\"profile\":{\"accountId\":\"123456\",\"onlineId\":\"publicplayer\",\"aboutMe\":\"BUDDY-ABCDEF\"}}");
		assertThat(client.publicProfile("123456", "PublicPlayer"))
			.isEqualTo(new PsnClient.PublicProfile("publicplayer", "BUDDY-ABCDEF"));
		verify(http, times(1)).send(anyString(), anyMap(), isNull(), eq(15), anyString());
	}

	@Test
	void rejectsLegacyBioFromAnotherAccount() {
		respond(LEGACY, 200,
				"{\"profile\":{\"accountId\":\"654321\",\"onlineId\":\"PublicPlayer\",\"aboutMe\":\"BUDDY-ABCDEF\"}}");
		assertThatThrownBy(() -> client.publicProfile("123456", "PublicPlayer")).isInstanceOf(ApiFailure.class)
			.hasMessage("psn_data_unavailable");
	}

	@Test
	void rejectsLegacyProfileWithAnUnexpectedOnlineId() {
		respond(LEGACY, 200,
				"{\"profile\":{\"accountId\":\"123456\",\"onlineId\":\"AnotherPlayer\",\"aboutMe\":\"BUDDY-ABCDEF\"}}");
		assertThatThrownBy(() -> client.publicProfile("123456", "PublicPlayer")).isInstanceOf(ApiFailure.class)
			.hasMessage("psn_data_unavailable");
	}

	@Test
	void preservesAnEmptyPublicBio() {
		respond(LEGACY, 200, "{\"profile\":{\"accountId\":\"123456\",\"onlineId\":\"PublicPlayer\",\"aboutMe\":\"\"}}");
		assertThat(client.publicProfile("123456", "PublicPlayer").aboutMe()).isEmpty();
	}

	@Test
	void preservesProviderAuthenticationErrors() {
		respond(LEGACY, 401, "{}");
		assertThatThrownBy(() -> client.publicProfile("123456", "PublicPlayer")).isInstanceOf(ApiFailure.class)
			.hasMessage("psn_reconnect_required");
	}

	@Test
	void rejectsInvalidOnlineIdsBeforeRequestingAProfile() {
		assertThatThrownBy(() -> client.publicProfile("123456", "Player/path")).isInstanceOf(ApiFailure.class)
			.hasMessage("psn_data_unavailable");
		verify(http, times(0)).send(anyString(), anyMap(), isNull(), eq(15), anyString());
	}

	@SuppressWarnings("unchecked")
	private void respond(String url, int status, String body) {
		HttpResponse<String> response = mock(HttpResponse.class);
		when(response.statusCode()).thenReturn(status);
		when(response.body()).thenReturn(body);
		when(http.send(eq(url), anyMap(), isNull(), eq(15), anyString())).thenReturn(response);
	}

}
