package com.trendswhat.hypebe.studio.service;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.trendswhat.hypebe.studio.domain.GenerationProvider;
import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.MusicGenerator;
import com.trendswhat.hypebe.studio.domain.ScriptGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class StudioProviders {
	private final Map<String, ScriptGenerator> scripts;
	private final Map<String, MediaGenerator> videos;
	private final Map<String, MusicGenerator> tracks;
	private final String defaultScript;
	private final String defaultVideo;
	private final String defaultMusic;

	public StudioProviders(List<ScriptGenerator> scripts, List<MediaGenerator> videos, List<MusicGenerator> tracks,
			@Value("${studio.script.provider:openai}") String defaultScript,
			@Value("${studio.media.provider:agnes}") String defaultVideo,
			@Value("${studio.music.provider:ace-step}") String defaultMusic) {
		this.scripts = byId(scripts, ScriptGenerator::id);
		this.videos = byId(videos, MediaGenerator::id);
		this.tracks = byId(tracks, MusicGenerator::id);
		this.defaultScript = defaultScript;
		this.defaultVideo = switch (defaultVideo) {
			case "agnes" -> AgnesVideoGenerator.ID;
			case "byteplus" -> BytePlusVideoGenerator.ID;
			default -> defaultVideo;
		};
		this.defaultMusic = defaultMusic;
	}

	ScriptGenerator script() { return scripts.get(defaultScript); }
	public ScriptGenerator script(String id) { return id == null ? script() : scripts.get(id); }
	public MediaGenerator video() { return videos.get(defaultVideo); }
	public MusicGenerator music() { return tracks.get(defaultMusic); }
	MusicGenerator music(String id) { return tracks.get(id); }
	public MediaGenerator video(String id) { return videos.get(id); }

	GenerationProvider forAsset(Studio.Asset asset) {
		return asset.segment() == null ? music(asset.provider()) : video(asset.provider());
	}

	private static <T> Map<String, T> byId(List<T> adapters, Function<T, String> id) {
		return adapters.stream().collect(Collectors.toUnmodifiableMap(id, Function.identity()));
	}
}
