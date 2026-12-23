package com.trendswhat.hypebe.production.domain;

import java.util.UUID;

/** An invalidation only. Clients fetch the current, owner-checked view. */
public record ProductionChanged(UUID id, boolean wakeWorker) {}
