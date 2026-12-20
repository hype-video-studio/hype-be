package com.trendswhat.hypebe.flow.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.flow.service.TravelBrief;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class DestinationErrors {
	record Rejection(String code, @JsonInclude(JsonInclude.Include.NON_NULL) String suggestion) {}

	@ExceptionHandler(TravelBrief.InvalidDirection.class)
	@ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
	Rejection invalidDirection() {
		return new Rejection("TRAVEL_DIRECTION_REQUIRED", null);
	}

	@ExceptionHandler(TravelDestinations.Required.class)
	@ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
	Rejection destinationRequired(TravelDestinations.Required error) {
		return rejection(error);
	}

	static Rejection rejection(TravelDestinations.Required error) {
		return new Rejection(switch (error.issue) {
			case DESTINATION -> "TRAVEL_DESTINATION_REQUIRED";
			case DINING -> "TRAVEL_DINING_UNSUPPORTED";
			case CAFE -> "TRAVEL_CAFE_UNSUPPORTED";
			case BUSINESS -> "TRAVEL_BUSINESS_UNSUPPORTED";
			case NO_MATCH -> "TRAVEL_THEME_UNAVAILABLE";
		}, error.suggestion);
	}
}
