package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Service;

import static com.trendswhat.hypebe.studio.domain.Studio.Status.*;

@Service
public class StudioSoundtrackService {
	private final StudioRepository jobs;
	private final StudioFiles files;
	private final StudioQueries queries;

	public StudioSoundtrackService(StudioRepository jobs, StudioFiles files,
			StudioQueries queries) {
		this.jobs = jobs;
		this.files = files;
		this.queries = queries;
	}

	public StudioDtos.View uploadAudio(UUID id, long owner, long length, InputStreamSource source) {
		var job = queries.load(id, owner);
		requireAudioReview(job);
		if (length > 20_000_000) throw new DomainException(DomainException.Reason.MEDIA_TOO_LARGE);
		String upload;
		try (var input = source.getInputStream()) {
			upload = files.saveAudio(id, input);
		} catch (IOException ex) {
			throw DomainException.processingFailed();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
		if (!replaceAudio(job, owner, upload, false)) {
			files.removeAudio(id, upload);
			throw DomainException.conflict();
		}
		files.removeAudio(id, job.audioUpload());
		return queries.view(id, owner);
	}

	public StudioDtos.View removeAudio(UUID id, long owner) {
		var job = queries.load(id, owner);
		requireAudioReview(job);
		if (job.audioUpload() != null) {
			if (!replaceAudio(job, owner, null, false)) throw DomainException.conflict();
			files.removeAudio(id, job.audioUpload());
		}
		return queries.view(id, owner);
	}

	public Path uploadedAudio(UUID id, long owner) {
		var job = queries.load(id, owner);
		if (job.audioUpload() == null) throw DomainException.missing();
		return files.audio(id, job.audioUpload());
	}

	public StudioDtos.View muteAudio(UUID id, long owner) {
		var job = queries.load(id, owner);
		requireAudioReview(job);
		if (!replaceAudio(job, owner, null, true)) throw DomainException.conflict();
		files.removeAudio(id, job.audioUpload());
		return queries.view(id, owner);
	}

	private boolean replaceAudio(Studio.Job job, long owner, String upload, boolean mute) {
		var selection = job.selection();
		if (mute) selection = selection.withoutScore();
		var assets = job.assets().stream()
				.filter(asset -> asset.segment() != null || (!mute && upload == null)).toList();
		var status = job.status() == VIDEO_UNCERTAIN ? VIDEO_FAILED : job.status();
		return jobs.updateRenderState(job, owner, status, selection, upload, assets);
	}

	private static void requireAudioReview(Studio.Job job) {
		if (!job.audioRecoverable()) throw DomainException.conflict();
	}
}
