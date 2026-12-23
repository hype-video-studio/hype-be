package com.trendswhat.hypebe.studio.service;

import java.util.Set;
import java.util.stream.Collectors;

import com.trendswhat.hypebe.MapperTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.junit.jupiter.api.Assertions.*;

@Import(MapperTestConfig.class)
@SpringBootTest(properties = {
		"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
		"GOOGLE_CLIENT_ID=test-client",
		"GOOGLE_CLIENT_SECRET=test-secret",
		"studio.script.provider=local",
		"studio.model-store.directory=build/test-models",
		"studio.worker.enabled=false"
})
class LocalStudioContextTest {
	@MockitoBean private LocalVideoWorker worker;

	@Test
	void localControllersAndTheirServicesAreWiredTogether(@Autowired RequestMappingHandlerMapping requestMappingHandlerMapping) {
		var paths = requestMappingHandlerMapping.getHandlerMethods().keySet().stream()
				.flatMap(mapping -> mapping.getPatternValues().stream()).collect(Collectors.toSet());
		for (var path : Set.of("/api/flows/local-project", "/api/studio/device/models", "/api/flows/{id}/studio/places",
				"/api/flows/{id}/studio/audio-edit/generate", "/api/flows/{id}/studio/motion",
				"/api/flows/{id}/studio/external", "/api/flows/{id}/studio/wan",
				"/api/flows/{id}/studio/audio-edit/exports", "/api/flows/{id}/studio/production")) {
			assertTrue(paths.contains(path), path);
		}
	}
}
