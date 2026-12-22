package com.trendswhat.hypebe.generation.dto;

import java.util.UUID;

import com.trendswhat.hypebe.generation.domain.ModelInstallation.Catalog;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Job;
import jakarta.validation.constraints.NotNull;

public final class ModelInstallDtos {
	private ModelInstallDtos() {}

	public record Menu(Catalog catalog, Job job, String csrf) {}
	public record Status(Job job) {}
	public record Stop(@NotNull UUID task) {}
}
