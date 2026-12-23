package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.studio.service.StudioFiles;

import static com.trendswhat.hypebe.studio.service.MediaProcess.clear;
import static com.trendswhat.hypebe.studio.service.MediaProcess.run;
import static com.trendswhat.hypebe.studio.service.StudioFiles.writeBounded;

public final class EditorAudioTracks {
	private EditorAudioTracks() {}

	public static StudioAudio.Media save(StudioFiles files, UUID flow, String name, InputStream content) throws IOException, InterruptedException {
		var id = UUID.randomUUID();
		var target = files.editorAudio(flow, id);
		Files.createDirectories(target.getParent());
		var work = Files.createTempDirectory(target.getParent(), "audio-media-");
		try {
			writeBounded(content, work.resolve("source"), StudioAudio.MAX_UPLOAD_BYTES);
			run(work, List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe", "-show_entries",
					"format=format_name,duration", "-of", "default=noprint_wrappers=1", "source"), 10);
			var fields = Files.readAllLines(work.resolve("process.out"));
			var format = fields.stream().filter(field -> field.startsWith("format_name=")).findFirst().orElse("");
			if (!format.equals("format_name=mp3") && !format.equals("format_name=wav")) {
				throw new IOException("Expected MP3 or WAV audio");
			}
			try {
				double seconds = Double.parseDouble(fields.stream().filter(field -> field.startsWith("duration="))
						.findFirst().orElse("duration=0").substring("duration=".length()));
				if (!Double.isFinite(seconds) || seconds <= 0 || seconds > StudioAudio.MAX_DURATION_SECONDS) {
					throw new IOException("Audio duration is outside the supported range");
				}
			} catch (NumberFormatException ex) {
				throw new IOException("Audio duration could not be read", ex);
			}
			run(work, List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-protocol_whitelist", "file,pipe",
					"-threads", "1", "-i", "source", "-map", "0:a:0", "-vn", "-t", Integer.toString(StudioAudio.MAX_DURATION_SECONDS),
					"-map_metadata", "-1", "-c:a", "pcm_s16le", "-ac", "2", "-ar", Integer.toString(StudioAudio.SAMPLE_RATE),
					"normalized.wav"), 35);
			run(work, List.of("ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries", "stream=duration_ts",
					"-of", "default=noprint_wrappers=1:nokey=1", "normalized.wav"), 10);
			int duration;
			try {
				duration = Integer.parseInt(Files.readString(work.resolve("process.out")).strip()) / StudioAudio.SAMPLES_PER_FRAME;
			} catch (NumberFormatException ex) {
				throw new IOException("Decoded audio duration could not be read", ex);
			}
			if (duration < 1) throw new IOException("Audio is shorter than one frame");
			Files.move(work.resolve("normalized.wav"), target, StandardCopyOption.ATOMIC_MOVE);
			return new StudioAudio.Media(id, name, duration);
		} finally {
			clear(work);
		}
	}

	public static List<Integer> waveform(StudioFiles files, UUID flow, StudioAudio.Media media) throws IOException {
		var source = files.editorAudio(flow, media.id());
		var cached = source.resolveSibling(source.getFileName() + ".waveform-v1");
		if (Files.isRegularFile(cached)) {
			return Files.readAllLines(cached).stream().map(Integer::parseInt).toList();
		}
		int buckets = Math.min(192, media.durationFrames());
		var peaks = new int[buckets];
		try (var sound = javax.sound.sampled.AudioSystem.getAudioInputStream(source.toFile())) {
			var format = sound.getFormat();
			int frameSize = format.getFrameSize();
			long frames = sound.getFrameLength();
			if (frames <= 0 || frameSize < 2 || frameSize > 4 || format.isBigEndian()
					|| format.getSampleSizeInBits() != 16 || frameSize != format.getChannels() * 2) {
				throw new IOException("Unexpected normalized audio format");
			}
			var buffer = new byte[4096 * frameSize];
			long offset = 0;
			for (int read; offset < frames && (read = sound.read(buffer)) != -1;) {
				for (int position = 0; position + frameSize <= read && offset < frames; position += frameSize, offset++) {
					int bucket = (int) (offset * buckets / frames);
					for (int channel = 0; channel < frameSize; channel += 2) {
						int sample = (short) ((buffer[position + channel] & 0xff) | buffer[position + channel + 1] << 8);
						peaks[bucket] = Math.max(peaks[bucket], Math.abs(sample));
					}
				}
			}
		} catch (javax.sound.sampled.UnsupportedAudioFileException invalid) {
			throw new IOException("Normalized audio is unreadable", invalid);
		}
		var waveform = java.util.Arrays.stream(peaks).map(peak -> peak * 100 / 32768).boxed().toList();
		var staged = Files.createTempFile(cached.getParent(), "waveform-", ".tmp");
		try {
			Files.write(staged, waveform.stream().map(String::valueOf).toList());
			Files.move(staged, cached, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(staged);
		}
		return waveform;
	}
}
