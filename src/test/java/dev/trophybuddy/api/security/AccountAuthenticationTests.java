package dev.trophybuddy.api.security;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AccountAuthenticationTests {

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private FirebaseIdentity identity;

	@Test
	void acceptsABearerIdentityOnAccountRoutesAndRejectsAnonymousCatalogueAccess() throws Exception {
		when(identity.verify("fixture-token")).thenReturn("fixture-uid");
		mvc.perform(post("/api/v1/account/display-name").header(HttpHeaders.AUTHORIZATION, "Bearer fixture-token")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"displayName\":\"\"}"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.error").value("invalid_display_name"));
		mvc.perform(get("/api/v1/games")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/catalog")).andExpect(status().isUnauthorized());
	}

}
