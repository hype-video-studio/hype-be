package com.trendswhat.hypebe;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
	private JdbcClient db;

	@Test
	void anonymousProfileRequiresAuthentication() throws Exception {
		mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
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

	@RestController
	static class ApiProbe {

		@GetMapping("/api/probe")
		String probe() {
			return "ok";
		}
	}
}
