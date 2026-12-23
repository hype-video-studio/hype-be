package com.trendswhat.hypebe.production.service;

import java.nio.file.Path;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.dto.ProductionDtos.View;
import com.trendswhat.hypebe.production.repository.ProductionRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProductionService {
	private final ProductionRepository repository;
	private final FlowRepository flows;
	private final StudioRepository jobs;
	private final ProductionMedia media;
	private final StudioFiles files;

	ProductionService(ProductionRepository repository, FlowRepository flows, StudioRepository jobs,
			ProductionMedia media, StudioFiles files) {
		this.flows = flows;
		this.jobs = jobs;
		this.repository = repository;
		this.media = media;
		this.files = files;
	}

	public View get(UUID id, long owner) {
		return repository.find(id, owner).map(View::from).orElse(null);
	}

	@Transactional
	public View command(UUID id, long owner, Production.Command c) {
		if (c.action() == null) throw DomainException.invalid();
		var flow = flows.lockForGeneration(id, owner).orElseThrow(DomainException::missing);
		if ("start".equals(c.action())) {
			if (flows.hasStudio(id)) throw DomainException.conflict();
			var p = Production.start(flow, c.ideaId());
			reserve(owner);
			repository.insert(id, p);
			return View.from(p);
		}
		var p = repository.find(id, owner).orElseThrow(DomainException::conflict);
		var before = p.phase;
		try {
			p.apply(c);
		} catch (IllegalArgumentException ex) {
			throw DomainException.invalid();
		} catch (IllegalStateException ex) {
			throw DomainException.conflict();
		}
		if ("approve".equals(c.action()) || "revise".equals(c.action())
				|| ("finish".equals(c.action()) && c.mode() != Studio.AudioMode.SILENT)
				|| ("retry".equals(c.action()) && !before.readingVideo() && before != Production.Phase.MIX)) reserve(owner);
		repository.save(id, p, null);
		return View.from(p);
	}

	private void reserve(long owner) {
		if (!jobs.reserveDailyRequest(owner)) throw DomainException.limitReached();
	}

	public record Asset(Path path, String contentType) {}

	public Asset asset(UUID id, String asset, long owner) {
		var p = repository.find(id, owner).orElseThrow(DomainException::missing);
		int i = asset.endsWith("1") ? 1 : 0;
		Path path;
		String type = "video/mp4";
		switch (asset) {
			case "reference-0", "reference-1" -> {
				if (p.photos[i] == null) throw DomainException.missing();
				path = files.photo(id, p.photos[i]);
				type = "image/jpeg";
			}
			case "cut-0", "cut-1" -> {
				if (!p.cutReady(i)) throw DomainException.missing();
				path = media.clip(id, i);
			}
			case "score" -> {
				if (p.score == null) throw DomainException.missing();
				path = files.editorAudio(id, p.score.id());
				type = "audio/wav";
			}
			case "final" -> {
				if (p.phase != Production.Phase.COMPLETE) throw DomainException.missing();
				path = p.score == null ? files.video(id) : media.preview(id);
			}
			default -> throw DomainException.missing();
		}
		return new Asset(path, type);
	}
}
