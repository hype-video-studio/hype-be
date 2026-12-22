package com.trendswhat.hypebe.auth.domain;

public record GuestAccount(String number, String passwordHash) {
	public static final String PREFIX = "guest:";

	public String subject() {
		return PREFIX + number;
	}
}
