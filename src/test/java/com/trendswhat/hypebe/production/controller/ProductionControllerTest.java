package com.trendswhat.hypebe.production.controller;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.production.service.ProductionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ProductionControllerTest {
	@Test void videoSupportsSeekingAndMissingFilesReturnNotFound(@TempDir Path root) throws Exception {
		var auth = mock(AuthService.class);
		var production = mock(ProductionService.class);
		var mvc = MockMvcBuilders.standaloneSetup(new ProductionController(auth, production)).build();
		Principal owner = () -> "owner";
		when(auth.userId(owner)).thenReturn(8L);
		var project = UUID.randomUUID();
		var file = Files.write(root.resolve("test.mp4"), new byte[] { 1, 2, 3, 4, 5 });
		when(production.asset(project, "final", 8L)).thenReturn(new ProductionService.Asset(file, "video/mp4"));
		var path = "/api/flows/{id}/studio/production/final";

		mvc.perform(get(path, project).principal(owner).header("Range", "bytes=1-3"))
				.andExpect(status().isPartialContent())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(header().string("Content-Range", "bytes 1-3/5"))
				.andExpect(content().contentType("video/mp4"))
				.andExpect(content().bytes(new byte[] { 2, 3, 4 }));
		Files.delete(file);
		mvc.perform(get(path, project).principal(owner)).andExpect(status().isNotFound());
	}
}
