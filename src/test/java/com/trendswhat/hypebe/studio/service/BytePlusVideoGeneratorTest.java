package com.trendswhat.hypebe.studio.service;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.GenerationProvider;
import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class BytePlusVideoGeneratorTest {
	private static final String TASKS = "https://ark.ap-southeast.bytepluses.com/api/v3/contents/generations/tasks";
	private static final String OUTPUT = "https://ark-content-generation-ap-southeast-1.tos-ap-southeast-1.volces.com/result.mp4";
	private static final String TICKET = "cgt-test-job";
	private final UUID flow = UUID.randomUUID();
	private final StudioFiles files = mock(StudioFiles.class);
	private final Studio.Photo photo = new Studio.Photo("https://example.com/photo.jpg", "https://example.com", "Credit", "CC BY");
	private final Studio.Cut cut = new Studio.Cut("Cut", "Haeundae", "Waves along the beach", "Slow push", null, photo, 0, 6, false);
	private final Studio.Segment segment = new Studio.Segment(0, 6, 6, List.of(new Studio.Shot(0, 0, 6)));
	private MockRestServiceServer remote;
	private BytePlusVideoGenerator adapter;

	@BeforeEach
	void client() throws Exception {
		var builder = RestClient.builder();
		remote = MockRestServiceServer.bindTo(builder).build();
		adapter = new BytePlusVideoGenerator(files, new ObjectMapper(), builder, "test-key", true);
		when(files.videoFirstFrame(flow, photo)).thenReturn("data:image/jpeg;base64,dGVzdA==");
	}

	@Test
	void submitsTheCutPhotoAndPollsTheSameTask() {
		remote.expect(requestTo(TASKS)).andExpect(method(HttpMethod.POST))
				.andExpect(header("Authorization", "Bearer test-key"))
				.andExpect(jsonPath("$.model").value("seedance-1-0-pro-250528"))
				.andExpect(jsonPath("$.resolution").value("720p"))
				.andExpect(jsonPath("$.ratio").value("9:16"))
				.andExpect(jsonPath("$.duration").value(6))
				.andExpect(jsonPath("$.watermark").value(false))
				.andExpect(jsonPath("$.content[1].role").value("first_frame"))
				.andExpect(jsonPath("$.content[1].image_url.url").value("data:image/jpeg;base64,dGVzdA=="))
				.andRespond(withSuccess("{\"id\":\"" + TICKET + "\"}", MediaType.APPLICATION_JSON));
		remote.expect(requestTo(TASKS + "/" + TICKET)).andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("{\"status\":\"running\"}", MediaType.APPLICATION_JSON));
		remote.expect(requestTo(TASKS + "/" + TICKET)).andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("{\"status\":\"succeeded\",\"content\":{\"video_url\":\"" + OUTPUT + "\"}}", MediaType.APPLICATION_JSON));

		var ticket = adapter.submitSegment(flow, segment, List.of(cut));
		assertEquals(TICKET, ticket);
		assertNull(adapter.poll(ticket).locator());
		assertEquals(new GenerationProvider.Result(OUTPUT, 100), adapter.poll(ticket));
		remote.verify();
	}

	@Test
	void treatsAFreeQuotaLimitAsTerminal() {
		remote.expect(requestTo(TASKS)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
				.contentType(MediaType.APPLICATION_JSON).body("{\"error\":{\"code\":\"SetLimitExceeded\"}}"));
		assertThrows(MediaGenerator.QuotaExhausted.class, () -> adapter.submitSegment(flow, segment, List.of(cut)));
		remote.verify();
	}

	@Test
	void refusesMixedReferencePhotosBeforeSubmission() {
		var other = new Studio.Cut("Cut 2", "Other", "Another place", "Pan", null,
				new Studio.Photo("https://example.com/other.jpg", "https://example.com", "Credit", "CC BY"), 3, 6, false);
		var mixed = new Studio.Segment(0, 6, 6, List.of(new Studio.Shot(0, 0, 3), new Studio.Shot(1, 3, 6)));
		assertThrows(MediaGenerator.Rejected.class, () -> adapter.submitSegment(flow, mixed, List.of(cut, other)));
		remote.verify();
	}

	@Test
	void keepsASharedReferenceAndEstimatesEachSecondOfTheActualRequestedClip() {
		var following = new Studio.Cut("Follow-up", cut.place(), "Closer view", "Continue moving", null,
				photo, 6, 12, true);
		var grouped = new Studio.Segment(0, 12, 12, List.of(new Studio.Shot(0, 0, 6), new Studio.Shot(1, 6, 12)));
		remote.expect(requestTo(TASKS))
				.andExpect(jsonPath("$.duration").value(12))
				.andExpect(jsonPath("$.content.length()").value(2))
				.andExpect(jsonPath("$.content[0].text").value(containsString("without a jump cut")))
				.andRespond(withSuccess("{\"id\":\"" + TICKET + "\"}", MediaType.APPLICATION_JSON));

		assertEquals(TICKET, adapter.submitSegment(flow, grouped, List.of(cut, following)));
		var shortWork = Studio.VideoWork.of(List.of(segment), adapter);
		var fullWork = Studio.VideoWork.of(List.of(grouped), adapter);
		assertEquals(0, shortWork.estimatedUsd().multiply(java.math.BigDecimal.TWO).compareTo(fullWork.estimatedUsd()));
		assertEquals(12, fullWork.seconds());
		assertEquals(0, fullWork.estimatedUsd().compareTo(new java.math.BigDecimal("0.61776")));
		remote.verify();
	}

	@Test
	void canReadExistingTasksWhenFreeOnlyHasNotBeenConfirmed() {
		var disabled = new BytePlusVideoGenerator(files, new ObjectMapper(), RestClient.builder(), "test-key", false);
		assertFalse(disabled.available());
		assertTrue(disabled.canRead());
		assertThrows(MediaGenerator.Rejected.class, () -> disabled.submitSegment(flow, segment, List.of(cut)));
	}
}
