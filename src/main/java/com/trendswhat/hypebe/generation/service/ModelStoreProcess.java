package com.trendswhat.hypebe.generation.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.trendswhat.hypebe.generation.domain.ModelInstallation.Catalog;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Event;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Phase;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Selection;
import com.trendswhat.hypebe.generation.service.LocalModelInstaller.Unavailable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import tools.jackson.databind.ObjectMapper;

final class ModelStoreProcess {
	@ConfigurationProperties("studio.model-store")
	record Options(Path directory, String drive) {}

	private final ObjectMapper json;
	private final Path script;
	private final String drive;

	ModelStoreProcess(Options options, ObjectMapper json) {
		this.json = json;
		this.script = options.directory().resolve("worker.py");
		this.drive = options.drive() == null ? "" : options.drive();
	}

	Catalog catalog() {
		return run(Map.of("command", "catalog", "drive", drive), null, 15, reader -> {
			String line = reader.readLine();
			if (line == null) throw new IOException();
			Catalog catalog = json.readValue(line, Catalog.class);
			if (catalog == null || catalog.plans() == null || catalog.plans().isEmpty()) throw new IOException();
			return catalog;
		});
	}

	Event install(Selection selection, AtomicBoolean cancel, Consumer<Event> progress) {
		var command = Map.of("command", "install", "drive", drive, "id", selection.id(),
				"revision", selection.revision(), "acceptLow", selection.acceptLow());
		return run(command, cancel, 3 * 3600, reader -> {
			for (String line; (line = reader.readLine()) != null;) {
				var event = json.readValue(line, Event.class);
				if (event.phase() == Phase.DONE || event.phase() == Phase.FAILED) return event;
				if (event.phase() == null || event.bytes() < 0 || event.bytes() > event.total()) throw new IOException();
				progress.accept(event);
			}
			throw new IOException();
		});
	}

	private interface Read<T> {
		T apply(java.io.BufferedReader reader) throws IOException;
	}

	private <T> T run(Object command, AtomicBoolean cancel, int seconds, Read<T> read) {
		if (!script.isAbsolute() || !Files.isRegularFile(script)) throw new Unavailable();
		Process process = null;
		try {
			// Only the launcher chooses the program. The request carries a model ID and a revision.
			process = new ProcessBuilder("python3", "-I", "-B", "-u", script.toString())
					.redirectError(ProcessBuilder.Redirect.DISCARD).start();
			process.getOutputStream().write(json.writeValueAsBytes(command));
			process.getOutputStream().write('\n');
			process.getOutputStream().flush();
			Process child = process;
			Thread.ofVirtual().start(() -> supervise(child, cancel, seconds));
			try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
				T result = read.apply(reader);
				if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) throw new Unavailable();
				return result;
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new Unavailable();
		} catch (IOException | RuntimeException failure) {
			throw new Unavailable();
		} finally {
			if (process != null && process.isAlive()) process.destroyForcibly();
		}
	}

	private static void supervise(Process process, AtomicBoolean cancel, int seconds) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
		try {
			while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
				if (System.nanoTime() >= deadline || (cancel != null && cancel.get())) {
					// Closing stdin lets the worker remove staged files before it exits.
					process.getOutputStream().close();
					if (cancel == null || !process.waitFor(40, TimeUnit.SECONDS)) process.destroyForcibly();
					return;
				}
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			process.destroyForcibly();
		} catch (IOException ignored) {
			if (process.isAlive()) process.destroyForcibly();
		}
	}
}
