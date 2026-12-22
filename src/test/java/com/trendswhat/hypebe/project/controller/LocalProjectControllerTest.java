package com.trendswhat.hypebe.project.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.project.service.LocalImportService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LocalProjectControllerTest {
	@Test void createdProjectAndImportFailureKeepTheirResponseBodies() throws Exception {
		var auth = mock(AuthService.class);
		var imports = mock(LocalImportService.class);
		var mvc = MockMvcBuilders.standaloneSetup(new LocalProjectController(auth, imports)).build();
		Principal owner = () -> "owner";
		when(auth.userId(owner)).thenReturn(8L);
		var project = UUID.randomUUID();
		var failure = mock(LocalImportService.ImportFailure.class);
		when(failure.getMessage()).thenReturn("영상 준비에 실패했어요.");
		when(imports.create(8L, "경주", true, false, false, null)).thenReturn(project).thenThrow(failure);
		var request = multipart("/api/flows/local-project").principal(owner)
				.header("X-Hype-Import", "1").param("title", "경주").param("sample", "true");

		mvc.perform(request).andExpect(status().isCreated())
				.andExpect(jsonPath("$.id").value(project.toString()));
		mvc.perform(request).andExpect(status().is(422))
				.andExpect(jsonPath("$.status").value(422))
				.andExpect(jsonPath("$.detail").value("영상 준비에 실패했어요."));
	}
}
