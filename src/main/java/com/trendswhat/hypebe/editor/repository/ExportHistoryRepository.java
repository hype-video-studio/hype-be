package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.ExportSnapshot;
import com.trendswhat.hypebe.editor.domain.ExportSnapshot.Entry;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class ExportHistoryRepository {
	private final ExportHistoryMapper db;
	private final ObjectMapper json;

	public ExportHistoryRepository(ExportHistoryMapper db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public String remember(UUID flow, long owner, ExportSnapshot snapshot) {
		var bytes = json.writeValueAsBytes(snapshot);
		String id = Studio.digest(bytes);
		db.remember(flow.toString(), owner, id, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
		return id;
	}

	public List<Entry> list(UUID flow, int limit, int offset) {
		return db.list(flow.toString(), limit, offset).stream()
				.map(row -> {
					var state = json.readValue(row.snapshot(), ExportSnapshot.class);
					return new Entry(row.id(), state.video(), row.stamp(), state.timeline().clips().size(),
							(int) state.audio().clips().stream().filter(c -> !c.muted() && c.volume() > 0).count(),
							state.captions(), state.burned(), EditorResolution.orHD(state.resolution()));
				}).toList();
	}

	public Optional<ExportSnapshot> load(UUID flow, long owner, String id) {
		return db.load(flow.toString(), id, owner).map(raw -> json.readValue(raw, ExportSnapshot.class));
	}
}
