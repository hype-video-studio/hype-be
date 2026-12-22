package com.trendswhat.hypebe.studio.controller;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioPhotoService;
import com.trendswhat.hypebe.studio.service.StudioProviders;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import com.trendswhat.hypebe.studio.service.StudioReferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class StudioPhotoRecoveryTest {
	@TempDir Path storage;

	@Test
	void restoresTheOriginalPhotoWhenAnOwnerOpensAnOlderProject() throws IOException {
		var original = jpeg();
		var photo = photo(null);
		var files = filesReturning(photo, original);
		var flow = UUID.randomUUID();
		var response = editor(flow, photo, files).photo(flow, 0, owner());
		try (var content = response.getBody().getInputStream()) {
			assertArrayEquals(original, content.readAllBytes());
		}
		assertTrue(Files.isRegularFile(files.photo(flow, photo)));
	}

	@Test
	void leavesTheFileMissingWhenTheOriginalUrlReturnsDifferentBytes() throws IOException {
		var photo = photo("0".repeat(64));
		var files = filesReturning(photo, jpeg());
		var flow = UUID.randomUUID();
		var controller = editor(flow, photo, files);

		var error = assertThrows(DomainException.class, () -> controller.photo(flow, 0, owner()));
		assertEquals(DomainException.Reason.MISSING, error.reason());
		assertFalse(Files.exists(files.photo(flow, photo)));
	}

	private StudioFiles filesReturning(Studio.Photo photo, byte[] source) {
		var builder = RestClient.builder();
		var server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo(photo.url())).andRespond(withSuccess(source, MediaType.IMAGE_JPEG));
		var files = new StudioFiles();
		ReflectionTestUtils.setField(files, "root", storage);
		ReflectionTestUtils.setField(files, "web", builder.build());
		return files;
	}

	private static StudioPhotoController editor(UUID flow, Studio.Photo photo, StudioFiles files) {
		var jobs = mock(StudioRepository.class);
		var users = mock(UserRepository.class);
		when(users.idForSubject("owner")).thenReturn(42L);
		var cut = new Studio.Cut("첫 컷", "경주 월정교", "다리 전경", "접근", null, photo, 0, 30, false);
		var script = new Studio.Script("월정교", null, List.of(cut));
		var job = new Studio.Job(flow, "여행", Studio.Status.REVIEW, null, script,
				List.of(), null, null, null, null, null, null, null);
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(job));
		return new StudioPhotoController(new AuthService(users), new StudioPhotoService(jobs, files, mock(StudioReferences.class),
				java.util.Optional.empty(), mock(TravelDestinations.class),
				new StudioQueries(jobs, mock(StudioProviders.class), files, java.util.Optional.empty())));
	}

	private static Principal owner() {
		var user = mock(Principal.class);
		when(user.getName()).thenReturn("owner");
		return user;
	}

	private static Studio.Photo photo(String hash) {
		var url = "https://tong.visitkorea.or.kr/photos/test.jpg";
		return new Studio.Photo(url, url, "한국관광공사", "공공누리 제1유형", null, null, hash);
	}

	private static byte[] jpeg() throws IOException {
		var bytes = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB), "jpg", bytes);
		return bytes.toByteArray();
	}
}
