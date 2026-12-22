package com.trendswhat.hypebe.studio.service;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import com.trendswhat.hypebe.flow.service.TourismIdeaGenerator;
import com.trendswhat.hypebe.studio.domain.PhotoChoice;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
		"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
		"GOOGLE_CLIENT_ID=test-client",
		"GOOGLE_CLIENT_SECRET=test-secret",
		"studio.worker.enabled=false"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class PhotoChoiceSecurityTest {
	private static final String PHOTO = "/api/flows/{id}/studio/photos/0";
	private final Studio.Job job = editableProject();

	@Autowired MockMvc mvc;
	@Autowired ObjectMapper json;
	@MockitoBean JdbcClient db;
	@MockitoBean CityPromotionCatalog catalog;
	@MockitoBean TourismIdeaGenerator ideas;
	@MockitoBean UserRepository users;
	@MockitoBean StudioRepository jobs;
	@MockitoBean LocalStoryboards local;
	@MockitoBean StudioReferences references;

	private static Studio.Job editableProject() {
		var cut = new Studio.Cut("다리", "월정교", "월정교 야경", "Slow pan", null, null, 0, 30, false);
		var selection = new Studio.Selection("story", "경주", "월정교", Studio.AudioMode.SILENT);
		return new Studio.Job(UUID.randomUUID(), "경주 월정교 야경", Studio.Status.REVIEW, selection,
				new Studio.Script("경주", null, List.of(cut)), List.of(), null, null, null, "saved", null, "local", null);
	}

	@BeforeEach
	void setup() {
		when(users.idForSubject("owner")).thenReturn(42L);
		when(users.idForSubject("other")).thenReturn(43L);
		when(jobs.find(job.id(), 42L)).thenReturn(Optional.of(job));
		when(local.lookupEnabled()).thenReturn(true);
		when(references.imageGenerationAvailable()).thenReturn(true);
	}

	@Test
	void quickChoicesAuthorizeAnExplicitRequestInTheSameSession() throws Exception {
		var session = signedIn("owner");
		var csrf = choices(session, job);
		verifyNoGeneration();
		when(jobs.reservePhotoChoice(job, 42L)).thenReturn(true);
		var photo = Studio.Photo.local(Studio.PhotoOrigin.AI, "fixture", "hash");
		when(references.createChoice(job, 0)).thenReturn(new PhotoChoice("alternative", photo));

		mvc.perform(generate(session).header("X-CSRF-TOKEN", csrf))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value("alternative"))
				.andExpect(jsonPath("$.photo.origin").value("AI"));
		verify(jobs).reservePhotoChoice(job, 42L);
		verify(references).createChoice(job, 0);
	}

	@Test
	void missingOrCrossSessionHeaderNeverReachesGeneration() throws Exception {
		var session = signedIn("owner");
		var csrf = choices(session, job);
		mvc.perform(generate(session)).andExpect(status().isForbidden());
		mvc.perform(generate(signedIn("owner")).header("X-CSRF-TOKEN", csrf)).andExpect(status().isForbidden());
		verifyNoGeneration();
	}

	@Test
	void aValidSessionCannotReadOrGenerateForAnotherOwner() throws Exception {
		mvc.perform(get(PHOTO + "/choices?quick=true", job.id())).andExpect(status().isUnauthorized());
		var session = signedIn("other");
		var other = editableProject();
		when(jobs.find(other.id(), 43L)).thenReturn(Optional.of(other));
		var csrf = choices(session, other);
		mvc.perform(get(PHOTO + "/choices?quick=true", job.id()).session(session)).andExpect(status().isNotFound());
		mvc.perform(generate(session).header("X-CSRF-TOKEN", csrf)).andExpect(status().isNotFound());
		verifyNoGeneration();
	}

	private String choices(MockHttpSession session, Studio.Job project) throws Exception {
		var result = mvc.perform(get(PHOTO + "/choices?quick=true", project.id()).session(session))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.choices").isArray())
				.andExpect(jsonPath("$.choices").isEmpty())
				.andExpect(jsonPath("$.timeOfDay").value("밤"))
				.andExpect(jsonPath("$.alternativeId").doesNotExist())
				.andExpect(jsonPath("$.generationAvailable").value(true))
				.andReturn();
		var csrf = json.readTree(result.getResponse().getContentAsByteArray()).path("csrf").asString("");
		assertFalse(csrf.isBlank());
		return csrf;
	}

	private MockHttpServletRequestBuilder generate(MockHttpSession session) {
		return post(PHOTO + "/generate", job.id()).session(session).contentType(MediaType.APPLICATION_JSON)
				.content("{\"revision\":\"" + job.scriptRevision() + "\"}");
	}

	private void verifyNoGeneration() {
		verify(jobs, never()).reservePhotoChoice(any(), anyLong());
		verify(references, never()).createChoice(any(), anyInt());
	}

	private static MockHttpSession signedIn(String subject) {
		var user = mock(Principal.class);
		when(user.getName()).thenReturn(subject);
		var authentication = UsernamePasswordAuthenticationToken.authenticated(user, null, List.of());
		var session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(authentication));
		return session;
	}
}
