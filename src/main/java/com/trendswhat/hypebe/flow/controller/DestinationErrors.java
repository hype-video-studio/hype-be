package com.trendswhat.hypebe.flow.controller;

import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.flow.service.TravelBrief;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class DestinationErrors {
	record Rejection(String code) {}

	@ExceptionHandler(TravelBrief.InvalidDirection.class)
	@ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
	Rejection invalidDirection() {
		return new Rejection("TRAVEL_DIRECTION_REQUIRED");
	}

	@ExceptionHandler(TravelDestinations.Required.class)
	@ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
	Rejection destinationRequired() {
		return new Rejection("TRAVEL_DESTINATION_REQUIRED");
	}
}
