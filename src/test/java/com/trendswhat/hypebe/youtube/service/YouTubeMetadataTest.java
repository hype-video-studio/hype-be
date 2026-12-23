package com.trendswhat.hypebe.youtube.service;

import java.util.List;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.EditorDtos.TimelineView;
import com.trendswhat.hypebe.flow.service.OpenAiTravelChat;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Request;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class YouTubeMetadataTest {
	@Test
	void providerFailureStillAllowsReviewButNeverReplacesManualChanges() {
		var chat = mock(OpenAiTravelChat.class);
		when(chat.available()).thenReturn(true);
		when(chat.client()).thenThrow(new IllegalStateException("provider unavailable"));
		var service = new YouTubeMetadata(chat, JsonMapper.builder().build());
		var cuts = List.of(new StudioTimeline.SourceCut("서울", "<서울> 야경", 0, 720));
		var edit = StudioTimeline.original(cuts);
		var timeline = new TimelineView(cuts, edit, edit);
		var title = "가".repeat(99) + "🌃";
		var draft = service.generate(new Request(0L, null, 0L, true, title, null), timeline);
		assertEquals("가".repeat(99), draft.title());
		assertEquals("서울 야경\n\n#Shorts", draft.description());
		assertTrue(draft.reason().contains("초안"));
		assertThrows(DomainException.class, () -> service.generate(
				new Request(0L, null, 0L, true, title, "제목 변경"), timeline));
	}
}
