package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.flow.repository.FlowRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Don't hold database connections or locks while decoding video. */
@Service
class LocalProjects {
	private final FlowRepository flows;
	private final StudioVisualRepository visuals;
	private final JdbcClient db;
	private final JsonMapper json;

	LocalProjects(FlowRepository flows, StudioVisualRepository visuals, JdbcClient db, JsonMapper json) {
		this.flows = flows;
		this.visuals = visuals;
		this.db = db;
		this.json = json;
	}

	@Transactional
	void create(UUID id, long owner, Studio.Script script, List<StudioVisual.Asset> media) {
		var selection = new Studio.Selection(Studio.IdeaKind.kind1, script.title(),
				media.isEmpty() ? "경주 여행 샘플" : "내 사진과 영상",
				media.isEmpty() ? Studio.AudioMode.INSTRUMENTAL : Studio.AudioMode.SILENT);
		flows.insert(id, script.title(), owner);
		db.sql("""
				INSERT INTO flow_studio (flow_id, status, selection, script, assets, script_provider, changed_at)
				VALUES (?, 'COMPLETE', ?, ?, JSON_ARRAY(), 'local', CURRENT_TIMESTAMP(6))
				""").params(id.toString(), json.writeValueAsString(selection), json.writeValueAsString(script)).update();
		for (var asset : media) {
			if (!visuals.add(id, owner, asset)) throw new IllegalStateException("Could not add source");
		}
	}
}
