package com.trendswhat.hypebe.studio.domain;

import com.fasterxml.jackson.annotation.JsonInclude;

public record PhotoChoice(String id, Studio.Photo photo, @JsonInclude(JsonInclude.Include.NON_NULL) String timeOfDay) {
	public PhotoChoice(String id, Studio.Photo photo) { this(id, photo, null); }

	public PhotoChoice forLight(ShotLight light) {
		return light.specified() && !photo.pinned() ? new PhotoChoice(id, photo, light.label()) : this;
	}
}
