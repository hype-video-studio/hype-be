package com.trendswhat.hypebe.production.dto;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.studio.domain.Studio;

public final class ProductionDtos {
	private ProductionDtos() {}

	public record Snapshot(String csrf, View state) {}

	public record Card(String title, String prompt, String credit, String sourceUrl, String license, String hash,
			boolean missingReference, boolean ready, Production.Phase stage, boolean stopped) {
		static Card from(Production production, int index) {
			var scene = production.plan.cuts().get(index);
			var photo = production.photos[index];
			var url = photo == null ? null : photo.sourceUrl();
			return new Card(scene.title(), scene.prompt(), creditOf(photo), url != null && url.startsWith("https://") ? url : null,
					photo == null ? null : photo.license(), photo == null ? null : photo.contentHash(),
					production.referenceMissing(index), production.cutReady(index),
					production.parallel == null ? null : production.parallel.tasks[index].phase,
					production.parallel != null && production.parallel.tasks[index].error != null);
		}

		private static String creditOf(Studio.Photo photo) {
			if (photo == null) return null;
			if (photo.origin() == Studio.PhotoOrigin.AI) return "AI 생성";
			return photo.credit() == null ? "관광 사진" : photo.credit();
		}
	}

	public record View(String ideaId, UUID revision, Production.Phase phase, String error, int index, String summary,
			List<Card> cuts, List<Production.Revision> history, String instruction, Production.Music music,
			Studio.AudioMode mode, String direction, boolean scored) {
		public static View from(Production production) {
			var cards = new ArrayList<Card>();
			if (production.plan != null) {
				for (int i = 0; i < production.photos.length; i++) cards.add(Card.from(production, i));
			}
			return new View(production.idea.id(), production.revision, production.phase, production.error, production.index,
					production.plan == null ? null : production.plan.summary(), cards, production.history,
					production.instruction, production.music, production.mode, production.direction, production.score != null);
		}
	}
}
