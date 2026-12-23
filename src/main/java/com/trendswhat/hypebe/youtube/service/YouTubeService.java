package com.trendswhat.hypebe.youtube.service;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.ExportRequest;
import com.trendswhat.hypebe.editor.service.EditorAccess;
import com.trendswhat.hypebe.editor.service.StudioExportService;
import com.trendswhat.hypebe.editor.service.StudioTimelineService;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Proposal;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Session;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Stage;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Approval;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Request;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Suggestion;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Uploaded;
import com.trendswhat.hypebe.youtube.repository.YouTubeChannels;
import org.springframework.stereotype.Service;

@Service
public class YouTubeService {
	private final YouTubeChannels channels;
	private final YouTubeApi api;
	private final YouTubeUploader uploader;
	private final YouTubeMetadata metadata;
	private final StudioTimelineService timelines;
	private final StudioExportService exports;
	private final StudioFiles files;
	private final EditorAccess access;

	YouTubeService(YouTubeChannels channels, YouTubeApi api, YouTubeUploader uploader, YouTubeMetadata metadata, StudioTimelineService timelines,
			StudioExportService exports, StudioFiles files, EditorAccess access) {
		this.channels = channels;
		this.api = api;
		this.uploader = uploader;
		this.metadata = metadata;
		this.timelines = timelines;
		this.exports = exports;
		this.files = files;
		this.access = access;
	}

	public URI authorize(String state) { return api.authorize(state); }
	public void connect(Session session, String code) { channels.connect(session, api.exchange(code)); }

	public String channel(Session session) {
		var connected = channels.find(session);
		return connected == null ? null : connected.title();
	}

	public static final class UploadFailure extends RuntimeException {
		public UploadFailure(String code) { super(code); }
	}

	public static final class Reconnect extends RuntimeException {}

	private YouTubeChannel requireChannel(Session session) {
		var channel = channels.find(session);
		if (channel == null) throw new Reconnect();
		return channel;
	}

	public Suggestion propose(Session session, UUID flow, Request request) {
		var channel = requireChannel(session);
		var timeline = timelines.view(flow, request.pictureVersion(), session.owner());
		var edit = timeline.arrangement();
		if (edit.revision() != request.timelineRevision()) throw DomainException.conflict();
		if (edit.aspect() == StudioTimeline.Canvas.LANDSCAPE || edit.frames() > 180 * StudioTimeline.FRAMES_PER_SECOND)
			throw DomainException.invalid();
		var id = UUID.randomUUID();
		access.reserve(session.owner(), id);
		var draft = metadata.generate(request, timeline);
		channel.propose(new Proposal(id, flow, request.revision(), request.pictureVersion(),
				request.timelineRevision(), request.burnCaptions()));
		return new Suggestion(id, channel.title(), draft.title(), draft.description(), draft.reason());
	}

	public YouTubeChannel.Progress progress(Session session, UUID id) {
		return requireChannel(session).progress(id);
	}

	public Uploaded upload(Session session, UUID flow, Approval approval) {
		if (!approval.approved() || approval.description().getBytes(StandardCharsets.UTF_8).length > 5000)
			throw DomainException.invalid();
		var channel = requireChannel(session);
		var proposed = channel.claim(flow, approval.proposalId());
		var id = proposed.id();
		try {
			var video = exports.export(flow, session.owner(), new ExportRequest(proposed.revision(),
					proposed.pictureVersion(), proposed.timelineRevision(), proposed.burnCaptions(), EditorResolution.FHD));
			if (requireChannel(session) != channel) throw DomainException.conflict();
			channel.update(id, Stage.TRANSFERRING, null);
			var result = uploader.upload(channel, approval, files.editorExport(flow, video.id()));
			channel.update(id, Stage.COMPLETE, result.videoId());
			return result;
		} catch (RuntimeException failure) {
			channel.update(id, Stage.FAILED, null);
			if (failure instanceof Reconnect) channels.forget(session, channel);
			throw failure;
		}
	}
}
