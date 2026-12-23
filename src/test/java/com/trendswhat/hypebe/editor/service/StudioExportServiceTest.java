package com.trendswhat.hypebe.editor.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.ExportRequest;
import com.trendswhat.hypebe.editor.repository.StudioAudioRepository;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.editor.repository.StudioVisualRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StudioExportServiceTest {
	private final StudioQueries queries = mock(StudioQueries.class);
	private final StudioAudioRepository audio = mock(StudioAudioRepository.class);
	private final StudioTimelineRepository timelines = mock(StudioTimelineRepository.class);
	private final StudioVisualRepository visuals = mock(StudioVisualRepository.class);
	private final StudioFiles files = mock(StudioFiles.class);
	private final StudioTranscodeSlots slots = mock(StudioTranscodeSlots.class);
	private final StudioExportService service = new StudioExportService(queries, audio, timelines, visuals, files,
			slots, Optional.empty());
	private final UUID id = UUID.randomUUID();
	private final UUID version = UUID.randomUUID();
	private final ExportRequest export = new ExportRequest(0, version, 2L, true, EditorResolution.HD);

	@Test
	void checksOwnershipBeforeTouchingAnyMedia() {
		when(queries.load(id, 7)).thenThrow(DomainException.missing());
		assertEquals(DomainException.Reason.MISSING, assertThrows(DomainException.class,
				() -> service.export(id, 7, export)).reason());
		verifyNoInteractions(audio, timelines, visuals, files, slots);
	}

	@Test
	void staleAudioRevisionCannotStartAnExport() {
		when(audio.arrangement(id)).thenReturn(new StudioAudio.Arrangement(1, true, List.of()));
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> service.export(id, 7, export)).reason());
		verifyNoInteractions(timelines, visuals, files, slots);
	}

	@Test
	void stalePictureRevisionRejectsOnlyAfterResolvingTheRequestedVersion() {
		var job = mock(Studio.Job.class);
		var cut = new Studio.Cut("scene", "place", "s", "m", null, null, 0, 30, false);
		var source = new Studio.Version(version, false, null, new Studio.Script("film", null, List.of(cut)),
				List.of(), null, List.of());
		var original = StudioTimeline.original(source.sourceCuts());
		when(queries.load(id, 7)).thenReturn(job);
		when(queries.editorSource(job, version)).thenReturn(source);
		when(audio.arrangement(id)).thenReturn(StudioAudio.Arrangement.empty());
		when(timelines.arrangement(id, version.toString(), original)).thenReturn(original);
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> service.export(id, 7, export)).reason());
		verify(timelines).arrangement(id, version.toString(), original);
		verifyNoInteractions(visuals, files, slots);
	}
}
