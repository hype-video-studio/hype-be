package com.trendswhat.hypebe.flow.controller;

import com.trendswhat.hypebe.flow.service.TravelDestinations;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class DestinationErrors {
	record Rejection(String code) {}

	@ExceptionHandler(TravelDestinations.Required.class)
	@ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
	Rejection destinationRequired() {
		return new Rejection("TRAVEL_DESTINATION_REQUIRED");
	}
}
