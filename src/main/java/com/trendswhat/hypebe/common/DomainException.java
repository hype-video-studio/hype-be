package com.trendswhat.hypebe.common;

/** A rejected operation. The HTTP boundary maps the reason to a response. */
public final class DomainException extends RuntimeException {
	public enum Reason {
		MISSING, CONFLICT, INVALID_INPUT, INVALID_SELECTION, INVALID_ROUTE, UNSUPPORTED_MEDIA, MEDIA_TOO_LARGE,
		PROCESSING_FAILED, PROVIDER_FAILURE, UNAVAILABLE, LIMIT_REACHED, INSUFFICIENT_RESOURCES, REQUIREMENTS_CHANGED
	}

	private final Reason reason;
	private final String detail;

	public DomainException(Reason reason) {
		this(reason, null);
	}

	public DomainException(Reason reason, String detail) {
		this(reason, detail, null);
	}

	public DomainException(Reason reason, String detail, Throwable cause) {
		super(detail == null ? reason.name() : detail, cause);
		this.reason = reason;
		this.detail = detail;
	}

	public Reason reason() { return reason; }
	public String detail() { return detail; }

	public static DomainException conflict() { return new DomainException(Reason.CONFLICT); }
	public static DomainException missing() { return new DomainException(Reason.MISSING); }
	public static DomainException invalid() { return new DomainException(Reason.INVALID_INPUT); }
	public static DomainException processingFailed() { return new DomainException(Reason.PROCESSING_FAILED); }
	public static DomainException unavailable() { return new DomainException(Reason.UNAVAILABLE); }
	public static DomainException limitReached() { return new DomainException(Reason.LIMIT_REACHED); }
}
