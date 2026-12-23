package com.trendswhat.hypebe.flow.controller;

import com.trendswhat.hypebe.flow.domain.TravelBrief;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.dto.FlowDtos.Rejection;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class DestinationErrors {
	@ExceptionHandler(TravelBrief.InvalidDirection.class)
	@ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
	Rejection invalidDirection() {
		return new Rejection("TRAVEL_DIRECTION_REQUIRED", null);
	}

	@ExceptionHandler(TravelDestination.Required.class)
	@ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
	Rejection destinationRequired(TravelDestination.Required error) {
		return rejection(error);
	}

	static Rejection rejection(TravelDestination.Required error) {
		return new Rejection(switch (error.issue) {
			case DESTINATION -> "TRAVEL_DESTINATION_REQUIRED";
			case DINING -> "TRAVEL_DINING_UNSUPPORTED";
			case CAFE -> "TRAVEL_CAFE_UNSUPPORTED";
			case BUSINESS -> "TRAVEL_BUSINESS_UNSUPPORTED";
			case NO_MATCH -> "TRAVEL_THEME_UNAVAILABLE";
		}, error.suggestion);
	}
}
