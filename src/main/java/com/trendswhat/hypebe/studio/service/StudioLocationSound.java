package com.trendswhat.hypebe.studio.service;

import java.util.List;

import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;

/** Keep sound recorded on location with the corresponding original picture frames. */
public final class StudioLocationSound {
	private StudioLocationSound() {}

	public static String filter(List<StudioTimeline.Clip> clips) {
		return filter(clips, 1);
	}

	public static String filter(List<StudioTimeline.Clip> clips, int source) {
		var graph = new StringBuilder("[").append(source).append(":a:0]aresample=48000,apad=whole_len=")
				.append(StudioTimeline.TOTAL_FRAMES * StudioAudio.SAMPLES_PER_FRAME)
				.append(",asplit=").append(clips.size());
		for (int i = 0; i < clips.size(); i++) graph.append("[in").append(i).append(']');
		for (int i = 0; i < clips.size(); i++) {
			var clip = clips.get(i);
			graph.append(";[in").append(i).append("]atrim=start_sample=")
					.append(clip.sourceInFrame() * StudioAudio.SAMPLES_PER_FRAME).append(":end_sample=")
					.append(clip.sourceOutFrame() * StudioAudio.SAMPLES_PER_FRAME)
					.append(",asetpts=N/SR/TB");
			if (clip.length() != clip.sourceLength()) {
				double rate = (double) clip.sourceLength() / clip.length();
				while (rate < 0.5) { graph.append(",atempo=0.5"); rate *= 2; }
				while (rate > 2.0) { graph.append(",atempo=2"); rate /= 2; }
				graph.append(",atempo=").append(rate).append(",apad,atrim=end_sample=")
						.append(clip.length() * StudioAudio.SAMPLES_PER_FRAME).append(",asetpts=N/SR/TB");
			}
			graph.append("[part").append(i).append(']');
		}
		graph.append(';');
		for (int i = 0; i < clips.size(); i++) graph.append("[part").append(i).append(']');
		return graph.append("concat=n=").append(clips.size()).append(":v=0:a=1[sound]").toString();
	}

	static void addTrack(List<LocalMovie.Shot> shots, List<String> args, StringBuilder graph) {
		int audioIndex = shots.size();
		for (int i = 0; i < shots.size(); i++) {
			var shot = shots.get(i);
			graph.append(';');
			if (shot.sound() == null) {
				graph.append("anullsrc=r=48000:cl=stereo,");
			} else {
				args.addAll(List.of("-stream_loop", "-1", "-i", shot.sound().toString()));
				graph.append('[').append(audioIndex++).append(":a:0]");
			}
			graph.append("atrim=end_sample=").append(shot.seconds() * StudioAudio.SAMPLE_RATE)
					.append(",asetpts=N/SR/TB[clip").append(i).append(']');
		}
		graph.append(';');
		for (int i = 0; i < shots.size(); i++) graph.append("[clip").append(i).append(']');
		graph.append("concat=n=").append(shots.size()).append(":v=0:a=1[sound]");
	}
}
