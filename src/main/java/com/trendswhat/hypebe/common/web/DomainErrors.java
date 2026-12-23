package com.trendswhat.hypebe.common.web;

import java.io.IOException;

import com.trendswhat.hypebe.common.DomainException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class DomainErrors {
	@ExceptionHandler(DomainException.class)
	void rejected(DomainException error, HttpServletResponse response) throws IOException {
		int code = status(error).value();
		if (error.detail() == null) response.sendError(code);
		else response.sendError(code, error.detail());
	}

	public static HttpStatus status(DomainException error) {
		return switch (error.reason()) {
			case MISSING -> HttpStatus.NOT_FOUND;
			case CONFLICT -> HttpStatus.CONFLICT;
			case INVALID_INPUT, INVALID_SELECTION -> HttpStatus.BAD_REQUEST;
			case PROCESSING_FAILED, INVALID_ROUTE -> HttpStatus.UNPROCESSABLE_CONTENT;
			case UNSUPPORTED_MEDIA -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
			case MEDIA_TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
			case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
			case LIMIT_REACHED -> HttpStatus.TOO_MANY_REQUESTS;
			case PROVIDER_FAILURE -> HttpStatus.BAD_GATEWAY;
			case REQUIREMENTS_CHANGED -> HttpStatus.PRECONDITION_FAILED;
			case INSUFFICIENT_RESOURCES -> HttpStatus.INSUFFICIENT_STORAGE;
		};
	}
}
