package com.trendswhat.hypebe.auth.dto;

import com.trendswhat.hypebe.auth.domain.UserProfile;

public record ProfileResponse(long id, String email, boolean isAdmin) {
	public static ProfileResponse from(UserProfile profile) {
		return new ProfileResponse(profile.id(), profile.email(), profile.isAdmin());
	}
}
