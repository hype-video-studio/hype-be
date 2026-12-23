package com.trendswhat.hypebe;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.domain.GuestAccount;
import com.trendswhat.hypebe.auth.domain.UserProfile;
import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.RecentFlow;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TourismIdeaGenerator;
import com.trendswhat.hypebe.project.repository.ProjectTrashMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
		"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
		"GOOGLE_CLIENT_ID=test-client",
		"GOOGLE_CLIENT_SECRET=test-secret",
		"studio.worker.enabled=false"
})
@AutoConfigureMockMvc
@Import({HypeBeApplicationTests.ApiProbe.class, MapperTestConfig.class})
class HypeBeApplicationTests {
	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private UserRepository users;

	@MockitoBean
	private FlowRepository flows;

	@MockitoBean
	private TourismIdeaGenerator generator;

	@MockitoBean
	private CityPromotionCatalog catalog;

	@MockitoBean
	private ProjectTrashMapper db;

	@Test
	void anonymousProfileRequiresAuthentication() throws Exception {
		mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
	}

	@Test
	void allowedFrontendCanReadAnonymousProfileResponse() throws Exception {
		mvc.perform(get("/api/auth/me").header(ORIGIN, "http://localhost:3003"))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3003"))
				.andExpect(header().string(ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
	}

	@Test
	void returnsProfileForAuthenticatedUser() throws Exception {
		when(users.profile("owner")).thenReturn(new UserProfile(42L, "owner@example.com", true));

		mvc.perform(get("/api/auth/me").session(signedIn("owner")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(42))
				.andExpect(jsonPath("$.email").value("owner@example.com"))
				.andExpect(jsonPath("$.isAdmin").value(true));
	}

	@Test
	void guestLoginCreatesAnOwnerSessionAndRejectsWrongCredentials() throws Exception {
		var number = "1234567";
		var hash = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4).encode(number);
		when(users.guest(number)).thenReturn(Optional.of(new GuestAccount(number, hash)));
		when(users.profile("guest:" + number)).thenReturn(new UserProfile(50L, null, false));

		var path = "/api/auth/guest";
		mvc.perform(post(path).param("username", number).param("password", number))
				.andExpect(status().isForbidden());
		mvc.perform(post(path).header(ORIGIN, "http://localhost:3003")
						.param("username", number).param("password", "wrong"))
				.andExpect(status().isUnauthorized());
		var login = mvc.perform(post(path).header(ORIGIN, "http://localhost:3003")
						.param("username", number).param("password", number))
				.andExpect(status().isNoContent())
				.andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3003")).andReturn();
		mvc.perform(get("/api/auth/me").session((MockHttpSession) login.getRequest().getSession(false)))
				.andExpect(status().isOk()).andExpect(jsonPath("$.id").value(50))
				.andExpect(jsonPath("$.isAdmin").value(false));
	}

	@Test
	void createsFlowForAuthenticatedOwner() throws Exception {
		when(users.idForSubject("owner")).thenReturn(42L);

		var result = mvc.perform(post("/api/flows").session(signedIn("owner"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"prompt":"  경주 여행 영상  "}
								"""))
				.andExpect(status().isCreated())
				.andReturn();

		var id = ArgumentCaptor.forClass(UUID.class);
		verify(flows).insert(id.capture(), eq("경주 여행 영상"), eq(42L));
		jsonPath("$.id").value(id.getValue().toString()).match(result);
	}

	@Test
	void returnsTheStoredProjectForTheSignedInOwnersRequestId() throws Exception {
		var requestId = UUID.randomUUID();
		var saved = UUID.randomUUID();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.insertOnce(any(), eq("경주 야경"), eq(42L), eq(requestId))).thenReturn(saved);
		when(flows.insertOnce(any(), eq("다른 주제"), eq(42L), eq(requestId))).thenThrow(DomainException.conflict());

		var body = """
				{"prompt":"%s","requestId":"%s"}
				""";
		mvc.perform(post("/api/flows").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
						.content(body.formatted("  경주 야경  ", requestId)))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(saved.toString()));
		mvc.perform(post("/api/flows").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
						.content(body.formatted("다른 주제", requestId)))
				.andExpect(status().isConflict());
	}

	@Test
	void acceptsCasualConversationAndNonTravelSubjectsWithoutCallingThePlanner() throws Exception {
		when(users.idForSubject("owner")).thenReturn(42L);
		for (var prompt : List.of("안녕", "서울 맛집", "주말에 집에서 화분을 돌보는 조용한 아침", "파이썬 기초를 설명하는 1분 영상")) {
			mvc.perform(post("/api/flows").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
					.content("{\"prompt\":\"" + prompt + "\"}"))
					.andExpect(status().isCreated());
			verify(flows).insert(org.mockito.ArgumentMatchers.any(), eq(prompt), eq(42L));
		}
		var id = UUID.randomUUID();
		when(flows.revise(id, 42L, "서울 맛집", "서울 야경")).thenReturn(true);
		mvc.perform(put("/api/flows/{id}/prompt", id).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"prompt":"서울 맛집","previous":"서울 야경"}
						""")).andExpect(status().isNoContent());
		verifyNoInteractions(generator);
	}

	@Test
	void doesNotSendAnOldUnplannedNonTravelTopicToTheModel() throws Exception {
		var id = UUID.randomUUID();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.lockForGeneration(id, 42L)).thenReturn(Optional.of(new Flow("집에서 차 한 잔", null)));
		mvc.perform(post("/api/flows/{id}/ideas", id).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("TRAVEL_DESTINATION_REQUIRED"));
		verifyNoInteractions(generator);
	}

	@Test
	void readsFlowOnlyForItsOwner() throws Exception {
		var id = UUID.randomUUID();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(users.idForSubject("other")).thenReturn(43L);
		when(flows.findByIdAndOwner(id, 42L)).thenReturn(Optional.of(new Flow("여행 영상", null)));

		mvc.perform(get("/api/flows/{id}", id).session(signedIn("owner")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.prompt").value("여행 영상"));
		mvc.perform(get("/api/flows/{id}", id).session(signedIn("other")))
				.andExpect(status().isNotFound());
		verify(flows).findByIdAndOwner(id, 43L);
	}

	@Test
	void streamsSavedTurnWithoutCallingTheModel() throws Exception {
		var id = UUID.randomUUID();
		var cards = java.util.stream.Stream.of("idea-1", "idea-2", "idea-3")
				.map(ideaId -> new FlowIdeas.Idea(ideaId, null, "제목", "첫 장면", null)).toList();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.claimPlanning(eq(id), eq(42L), any())).thenReturn(new Flow("경주 여행", cards));
		var stream = requestTurn(id);
		assertTrue(stream.contains("event:result") && stream.contains("경주 여행"), stream);
		verifyNoInteractions(generator);
	}

	@Test
	void streamsMissingFlowAsFailureWithoutCallingTheModel() throws Exception {
		var id = UUID.randomUUID();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.claimPlanning(eq(id), eq(42L), any())).thenThrow(com.trendswhat.hypebe.common.DomainException.missing());
		var stream = requestTurn(id);
		assertTrue(stream.contains("event:failure") && stream.lines().anyMatch(line -> line.matches("data: *404")), stream);
		verifyNoInteractions(generator);
	}

	private String requestTurn(UUID id) throws Exception {
		var result = mvc.perform(post("/api/flows/{id}/ideas?stream=true", id).session(signedIn("owner"))
				.contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
				.content("""
						{"previous":"경주 여행","message":"","count":0}
						""")).andReturn();
		result.getAsyncResult(5000);
		return result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
	}

	@Test
	void returnsStoredIdeasWithoutCallingTheModel() throws Exception {
		var id = UUID.randomUUID();
		var cards = java.util.stream.Stream.of("idea-1", "idea-2", "idea-3")
				.map(ideaId -> new FlowIdeas.Idea(ideaId, null, "제목", "첫 장면", null)).toList();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.lockForGeneration(id, 42L)).thenReturn(Optional.of(new Flow("여행", cards)));
		mvc.perform(post("/api/flows/{id}/ideas", id).session(signedIn("owner"))
						.contentType(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk()).andExpect(jsonPath("$.ideas[2].id").value("idea-3"));
		verifyNoInteractions(generator);
	}

	@Test
	void moreIdeasRequiresTheOwnerAndNeverBillsForAStaleListOrAnEighthCard() throws Exception {
		var id = UUID.randomUUID();
		var path = "/api/flows/" + id + "/ideas?more=true";
		var cards = java.util.stream.IntStream.range(0, 8).mapToObj(i -> new FlowIdeas.Idea(
				"idea-" + i, "경주", "경주 산책 " + i, "첫 장면 " + i, null)).toList();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(users.idForSubject("other")).thenReturn(43L);
		when(flows.lockForGeneration(id, 42L)).thenReturn(Optional.of(new Flow("경주 여행", cards)));
		var current = """
				{"knownCount":8,"previous":"경주 여행"}
				""";
		mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(current)).andExpect(status().isUnauthorized());
		mvc.perform(post(path).session(signedIn("other")).contentType(MediaType.APPLICATION_JSON).content(current))
				.andExpect(status().isNotFound());
		mvc.perform(post(path).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest());
		mvc.perform(post(path).session(signedIn("owner")).contentType(MediaType.TEXT_PLAIN).content(current))
				.andExpect(status().isUnsupportedMediaType());
		mvc.perform(post(path).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
						.header(ORIGIN, "https://outside.example").content(current)).andExpect(status().isForbidden());
		mvc.perform(post(path).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON).content(current))
				.andExpect(status().isConflict());
		mvc.perform(post(path).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
						.content(current.replace("8", "7")))
				.andExpect(status().isOk()).andExpect(jsonPath("$.ideas.length()").value(8))
				.andExpect(jsonPath("$.ideas[7].title").value("경주 산책 7"));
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
	void recentFlowsRequireSignInAndUseTheAuthenticatedOwner() throws Exception {
		var id = UUID.randomUUID();
		when(users.idForSubject("owner")).thenReturn(42L);
		when(users.idForSubject("other")).thenReturn(43L);
		when(flows.findRecentByOwner(42L, 13, 0L))
				.thenReturn(List.of(new RecentFlow(id, "월정교", "COMPLETE", 1)));
		when(flows.hasPendingVideo(42L)).thenReturn(true);
		when(flows.findRecentByOwner(43L, 13, 0L)).thenReturn(List.of());

		mvc.perform(get("/api/flows")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/flows").session(signedIn("owner")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].id").value(id.toString()))
				.andExpect(jsonPath("$.hasPendingVideo").value(true))
				.andExpect(jsonPath("$.items[0].coverCutIndex").value(1))
				.andExpect(jsonPath("$.hasMore").value(false));
		mvc.perform(get("/api/flows").session(signedIn("other")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items").isEmpty());
	}

	@Test
	void recentFlowsReturnTheRequestedPageWithAHasMoreFlag() throws Exception {
		when(users.idForSubject("owner")).thenReturn(42L);
		var page = java.util.stream.IntStream.range(0, 13)
				.mapToObj(index -> new RecentFlow(UUID.randomUUID(), "작업 " + index, "COMPLETE", null))
				.toList();
		when(flows.findRecentByOwner(42L, 13, 12L)).thenReturn(page);

		mvc.perform(get("/api/flows").param("page", "2").session(signedIn("owner")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items.length()").value(12))
				.andExpect(jsonPath("$.hasMore").value(true));
	}

	@Test
	void movingOneProjectToTrashChecksTheAuthenticatedOwner() throws Exception {
		var id = UUID.randomUUID();
		var path = "/api/flows/trash/move";
		var body = "{\"ids\":[\"" + id + "\"]}";
		mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(db);

		when(users.idForSubject("owner")).thenReturn(42L);
		when(users.idForSubject("other")).thenReturn(43L);
		var ids = List.of(id.toString());
		when(db.eligible(43L, ids)).thenReturn(List.of());
		when(db.eligible(42L, ids)).thenReturn(ids);
		when(db.moveBatch(42L, ids)).thenReturn(1);

		mvc.perform(post(path).session(signedIn("other")).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isConflict());
		verify(db).eligible(43L, ids);
		verify(db, org.mockito.Mockito.never()).moveBatch(org.mockito.ArgumentMatchers.anyLong(), any());
		mvc.perform(post(path).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isOk()).andExpect(jsonPath("$.count").value(1));
		verify(db).eligible(42L, ids);
		verify(db).moveBatch(42L, ids);
		verify(db).clearPending(42L, ids);
	}

	@Test
	void batchTrashRequiresLoginJsonAndExplicitApprovalBeforeAnyWrite() throws Exception {
		var path = "/api/flows/trash/";
		var revision = "a".repeat(64);
		mvc.perform(get(path + "preview")).andExpect(status().isUnauthorized());
		mvc.perform(post(path + "empty").contentType(MediaType.APPLICATION_JSON)
				.content("{\"confirmed\":true,\"revision\":\"" + revision + "\"}")).andExpect(status().isUnauthorized());
		mvc.perform(post(path + "move").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"ids\":[]}")).andExpect(status().isBadRequest());
		mvc.perform(post(path + "move").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"ids\":[null]}")).andExpect(status().isBadRequest());
		mvc.perform(post(path + "move").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"ids\":[\"../project\"]}")).andExpect(status().isBadRequest());
		mvc.perform(post(path + "empty").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"revision\":\"" + revision + "\"}")).andExpect(status().isBadRequest());
		mvc.perform(post(path + "empty").session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"confirmed\":true}")).andExpect(status().isBadRequest());
		mvc.perform(post(path + "empty").session(signedIn("owner")).contentType(MediaType.TEXT_PLAIN)
				.content("{}")).andExpect(status().isUnsupportedMediaType());
		for (String action : List.of("empty", "move"))
			mvc.perform(post(path + action).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
					.header(ORIGIN, "https://outside.example").content("{}")).andExpect(status().isForbidden());
		verifyNoInteractions(db, flows);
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
	void productionAllowsFrontendCsrfHeadersAndRequiresASessionToken() throws Exception {
		var path = "/api/flows/" + UUID.randomUUID() + "/studio/production";
		mvc.perform(options(path).header(ORIGIN, "http://localhost:3003")
				.header(ACCESS_CONTROL_REQUEST_METHOD, "POST")
				.header(ACCESS_CONTROL_REQUEST_HEADERS, "Content-Type, X-CSRF-TOKEN"))
				.andExpect(status().isOk())
				.andExpect(header().string("Access-Control-Allow-Headers", containsString("X-CSRF-TOKEN")));
		mvc.perform(post(path).session(signedIn("owner")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"action\":\"approve\",\"confirmed\":true}")).andExpect(status().isForbidden());
	}

	@Test
	void rejectsPreflightFromOtherOrigins() throws Exception {
		mvc.perform(options("/api/probe")
				.header(ORIGIN, "https://hype.trendswhat.com")
				.header(ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(status().isForbidden())
				.andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
	}

	@Test
	void versionMutationsRequireAuthAndReachMvcValidationFromTheStudio() throws Exception {
		var id = UUID.randomUUID();
		var path = "/api/flows/" + id + "/studio/video/versions";
		mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isUnauthorized());
		mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}").session(signedIn("owner"))
						.header(ORIGIN, "http://localhost:3003"))
				.andExpect(status().isBadRequest());
		mvc.perform(put(path + "/invalid-uuid/publish").session(signedIn("owner"))
						.header(ORIGIN, "http://localhost:3003"))
				.andExpect(status().isBadRequest());
		mvc.perform(put(path + "/invalid-uuid/publish").session(signedIn("owner"))
						.header(ORIGIN, "https://outside.example"))
				.andExpect(status().isForbidden());
	}

	@Test
	void unsignedReferenceIsUnavailableAndPhotoUploadChecksTheSession() throws Exception {
		var id = UUID.randomUUID();
		mvc.perform(get("/api/studio/references/{id}/not-a-file/0/invalid.jpg", id))
				.andExpect(status().isNotFound());
		var path = "/api/flows/" + id + "/studio/photos/0/upload";
		mvc.perform(put(path).contentType(MediaType.IMAGE_PNG).content(new byte[]{1}))
				.andExpect(status().isUnauthorized());
		mvc.perform(put(path).contentType(MediaType.IMAGE_PNG).content(new byte[]{1}).session(signedIn("owner"))
						.header(ORIGIN, "http://localhost:3003"))
				.andExpect(status().isBadRequest());
	}

	@ParameterizedTest
	@CsvSource({"MISSING,404", "CONFLICT,409", "INVALID_SELECTION,400", "INVALID_ROUTE,422",
			"UNSUPPORTED_MEDIA,415", "MEDIA_TOO_LARGE,413", "INVALID_INPUT,400", "PROCESSING_FAILED,422",
			"PROVIDER_FAILURE,502", "UNAVAILABLE,503", "LIMIT_REACHED,429", "INSUFFICIENT_RESOURCES,507",
			"REQUIREMENTS_CHANGED,412"})
	void domainRejectionsKeepTheApiStatus(DomainException.Reason reason, int expected) throws Exception {
		mvc.perform(get("/api/probe/{reason}", reason).session(signedIn("owner")))
				.andExpect(status().is(expected));
	}

	private MockHttpSession signedIn(String subject) {
		var user = mock(OidcUser.class);
		when(user.getName()).thenReturn(subject);
		var authentication = UsernamePasswordAuthenticationToken.authenticated(user, null, List.of());
		var session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(authentication));
		return session;
	}

	@RestController
	static class ApiProbe {
		@GetMapping("/api/probe/{reason}")
		void reject(@PathVariable DomainException.Reason reason) {
			throw new DomainException(reason);
		}

		@GetMapping("/api/probe")
		String probe() {
			return "ok";
		}
	}
}
