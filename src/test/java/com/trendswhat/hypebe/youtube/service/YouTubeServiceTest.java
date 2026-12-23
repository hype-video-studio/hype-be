package com.trendswhat.hypebe.youtube.service;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.EditorDtos.TimelineView;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.Export;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.ExportRequest;
import com.trendswhat.hypebe.editor.service.EditorAccess;
import com.trendswhat.hypebe.editor.service.StudioExportService;
import com.trendswhat.hypebe.editor.service.StudioTimelineService;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Session;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Approval;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Request;
import com.trendswhat.hypebe.youtube.repository.YouTubeChannels;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class YouTubeServiceTest {
	private final YouTubeChannels channels = new YouTubeChannels();
	private final YouTubeApi api = mock(YouTubeApi.class);
	private final YouTubeUploader uploader = mock(YouTubeUploader.class);
	private final YouTubeMetadata metadata = mock(YouTubeMetadata.class);
	private final StudioTimelineService timelines = mock(StudioTimelineService.class);
	private final StudioExportService exports = mock(StudioExportService.class);
	private final StudioFiles files = mock(StudioFiles.class);
	private final YouTubeService service = new YouTubeService(channels, api, uploader, metadata, timelines, exports, files, mock(EditorAccess.class));
	private final Session session = new Session(1, "session");
	private final YouTubeChannel channel = new YouTubeChannel("Channel", "access", Instant.now().plusSeconds(3600));
	private final UUID flow = UUID.randomUUID();
	private final Request request = new Request(4L, null, 2L, true, "Project", null);

	@Test
	void approvalIsExplicitBoundToSessionAndVersionAndSingleUse() {
		channels.connect(session, channel);
		var edit = new StudioTimeline.Arrangement(2, List.of(), List.of());
		var timeline = new TimelineView(List.of(), edit, edit);
		when(timelines.view(flow, null, 1)).thenReturn(timeline);
		when(metadata.generate(request, timeline)).thenReturn(new YouTubeMetadata.Draft("title", "description", "reason"));
		var id = service.propose(session, flow, request).proposalId();
		var approval = new Approval(id, true, "edited", "description", "private", false, true);
		assertThrows(DomainException.class, () -> service.upload(session, flow,
				new Approval(id, false, "edited", "description", "private", false, true)));
		assertThrows(YouTubeService.Reconnect.class, () -> service.upload(new Session(2, "session"), flow, approval));
		assertThrows(DomainException.class, () -> service.upload(session, UUID.randomUUID(), approval));
		verifyNoInteractions(uploader, api, exports);
		var video = Path.of("file.mp4");
		when(exports.export(flow, 1, new ExportRequest(4, null, 2L, true, EditorResolution.FHD)))
				.thenReturn(new Export("file", true, null, EditorResolution.FHD));
		when(files.editorExport(flow, "file")).thenReturn(video);
		when(uploader.upload(channel, approval, video)).thenAnswer(invocation -> {
			assertEquals(YouTubeChannel.Stage.TRANSFERRING, service.progress(session, id).stage());
			return new com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Uploaded("abc", "https://www.youtube.com/shorts/abc");
		});
		service.upload(session, flow, approval);
		assertEquals("abc", service.progress(session, id).videoId());
		assertThrows(DomainException.class, () -> service.progress(session, UUID.randomUUID()));
		assertThrows(DomainException.class, () -> service.upload(session, flow, approval));
		verify(uploader, times(1)).upload(channel, approval, video);
	}

	@Test
	void rejectsLandscapeAndStaleEditsBeforeGeneratingMetadata() {
		channels.connect(session, channel);
		var landscape = new StudioTimeline.Arrangement(2, List.of(), List.of(), null, null, null, null, StudioTimeline.Canvas.LANDSCAPE);
		when(timelines.view(flow, null, 1)).thenReturn(new TimelineView(List.of(), landscape, landscape),
				new TimelineView(List.of(), landscape, landscape.withRevision(3)));
		assertEquals(DomainException.Reason.INVALID_INPUT,
				assertThrows(DomainException.class, () -> service.propose(session, flow, request)).reason());
		assertEquals(DomainException.Reason.CONFLICT,
				assertThrows(DomainException.class, () -> service.propose(session, flow, request)).reason());
		verifyNoInteractions(uploader, api, metadata, exports);
	}
}
