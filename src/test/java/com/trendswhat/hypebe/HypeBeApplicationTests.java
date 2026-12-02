package com.trendswhat.hypebe;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.service.TourismIdeaGenerator;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.springframework.dao.CannotAcquireLockException;
import static org.mockito.Mockito.verifyNoInteractions;
import com.trendswhat.hypebe.flow.repository.FlowRepository;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
		"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
		"GOOGLE_CLIENT_ID=test-client",
		"GOOGLE_CLIENT_SECRET=test-secret"
})
@AutoConfigureMockMvc
@Import(HypeBeApplicationTests.ApiProbe.class)
class HypeBeApplicationTests {

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private Users users;

	@MockitoBean
	private FlowRepository flows;

	@MockitoBean
	private TourismIdeaGenerator generator;

	@Test
	void anonymousProfileRequiresAuthentication() throws Exception {
		mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
	}

	@Test
	void returnsProfileForAuthenticatedUser() throws Exception {
		when(users.profile("owner")).thenReturn(new Users.Profile(42L, "owner@example.com", true));

		mvc.perform(get("/api/auth/me").session(signedIn("owner")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(42))
				.andExpect(jsonPath("$.email").value("owner@example.com"))
				.andExpect(jsonPath("$.isAdmin").value(true));
	}

	@Test
	void createsFlowForAuthenticatedOwner() throws Exception {
		when(users.idForSubject("owner")).thenReturn(42L);

		var result = mvc.perform(post("/api/flows").session(signedIn("owner"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"prompt":"  여행 영상  "}
								"""))
				.andExpect(status().isCreated())
				.andReturn();

		var id = ArgumentCaptor.forClass(UUID.class);
		verify(flows).insert(id.capture(), eq("여행 영상"), eq(42L));
		jsonPath("$.id").value(id.getValue().toString()).match(result);
	}

	@Test
	void readsFlowOnlyForItsOwner() throws Exception {
		var id = UUID.randomUUID();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(users.idForSubject("other")).thenReturn(43L);
		when(flows.findByIdAndOwner(id, 42L)).thenReturn(Optional.of(new FlowRepository.Flow("여행 영상", null)));

		mvc.perform(get("/api/flows/{id}", id).session(signedIn("owner")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.prompt").value("여행 영상"));
		mvc.perform(get("/api/flows/{id}", id).session(signedIn("other")))
				.andExpect(status().isNotFound());
		verify(flows).findByIdAndOwner(id, 43L);
	}

	@Test
	void returnsStoredIdeasWithoutCallingTheModel() throws Exception {
		var id = UUID.randomUUID();
		var cards = java.util.Arrays.stream(FlowIdeas.Kind.values())
				.map(kind -> new FlowIdeas.Idea(kind, null, "제목", "첫 장면", null)).toList();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.lockForGeneration(id, 42L)).thenReturn(Optional.of(new FlowRepository.Flow("여행", cards)));
		mvc.perform(post("/api/flows/{id}/ideas", id).session(signedIn("owner"))
						.contentType(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk()).andExpect(jsonPath("$.ideas[2].kind").value("kind3"));
		verifyNoInteractions(generator);
	}

	@Test
	void waitsForAnotherGenerationWithoutStartingOne() throws Exception {
		var id = UUID.randomUUID();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.lockForGeneration(id, 42L)).thenThrow(new CannotAcquireLockException("busy"));
		mvc.perform(post("/api/flows/{id}/ideas", id).session(signedIn("owner"))
						.contentType(MediaType.APPLICATION_JSON)).andExpect(status().isAccepted());
		verifyNoInteractions(generator);
	}

	@Test
	void logoutInvalidatesSessionAndReturnsToFrontend() throws Exception {
		var session = new MockHttpSession();
		mvc.perform(post("/api/auth/logout").session(session).header(ORIGIN, "http://localhost:3003"))
				.andExpect(status().is3xxRedirection())
				.andExpect(header().string("Location", "http://localhost:3003/"));
		assertTrue(session.isInvalid());
	}

	@Test
	void logoutRejectsGet() throws Exception {
		mvc.perform(get("/api/auth/logout")).andExpect(status().isUnauthorized());
	}

	@Test
	void startsGoogleLoginWithRegisteredCallback() throws Exception {
		mvc.perform(get("/oauth2/authorization/google"))
				.andExpect(status().is3xxRedirection())
				.andExpect(header().string("Location", containsString("https://accounts.google.com/")))
				.andExpect(header().string("Location", containsString("redirect_uri=http://localhost:8080/login/oauth2/code/google")));
	}

	@Test
	void allowsPreflightFromLocalFrontend() throws Exception {
		mvc.perform(options("/api/probe")
				.header(ORIGIN, "http://localhost:3003")
				.header(ACCESS_CONTROL_REQUEST_METHOD, "GET")
				.header(ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type"))
				.andExpect(status().isOk())
				.andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3003"));
	}

	@Test
	void rejectsPreflightFromOtherOrigins() throws Exception {
		mvc.perform(options("/api/probe")
				.header(ORIGIN, "https://hype.trendswhat.com")
				.header(ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(status().isForbidden())
				.andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
	}

	private MockHttpSession signedIn(String subject) {
		var user = mock(OidcUser.class);
		when(user.getSubject()).thenReturn(subject);
		var authentication = UsernamePasswordAuthenticationToken.authenticated(user, null, List.of());
		var session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(authentication));
		return session;
	}

	@RestController
	static class ApiProbe {

		@GetMapping("/api/probe")
		String probe() {
			return "ok";
		}
	}
}
