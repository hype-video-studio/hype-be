package com.trendswhat.hypebe.production.domain;

import java.util.UUID;

public record ProductionWork(UUID id, long owner, Production state, String lease, boolean expired) {}
