package com.trendswhat.hypebe.studio;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A bounded portrait crop. Position is the percentage of available horizontal or vertical travel. */
final class PortraitCamera {
	private PortraitCamera() {}

	enum Move { STILL, PUSH, PULL, LEFT, RIGHT }

	record View(Integer index, Integer position, Move move) {
		boolean valid() {
			return index != null && index >= 0 && position != null && position >= 0 && position <= 100 && move != null;
		}

		// Crop once before scaling, then sample subpixel coordinates at the output frame rate.
		String filter(int frames, EditorResolution grid) {
			if (!valid() || frames < 2 || frames > StudioAudio.TOTAL_FRAMES) throw new IllegalArgumentException();
			int last = frames - 1;
			String base = "trim=end_frame=1,setsar=1,crop=w='min(iw,ih*9/16)':h='min(ih,iw*16/9)'"
					+ ":x=(iw-ow)*" + position + "/100:y=(ih-oh)*" + position + "/100:exact=1,"
					+ "scale=" + grid.width + ":" + grid.height + ":flags=lanczos+accurate_rnd" + LocalMovie.SDR + ",setsar=1,"
					+ "format=yuv420p,loop=loop=" + last + ":size=1:start=0,";
			if (move == Move.STILL) return base;
			// The same easing and crop margins are used by the browser preview.
			String t = "(0.5-0.5*cos(PI*on/" + last + "))";
			if (move == Move.PULL || move == Move.LEFT) t = "(1-" + t + ")";
			boolean pan = move == Move.LEFT || move == Move.RIGHT;
			String x = pan ? "W*0.08*" + t : "W*0.035*" + t;
			String right = pan ? "W*0.92+" + x : "W-" + x;
			String y = pan ? "H*0.04" : "H*0.035*" + t;
			return base + "perspective=eval=frame:interpolation=cubic:sense=source"
					+ ":x0=" + x + ":y0=" + y + ":x1=" + right + ":y1=" + y
					+ ":x2=" + x + ":y2=H-" + y + ":x3=" + right + ":y3=H-" + y + ",";
		}
	}

	static boolean available(Studio.Photo photo) {
		return photo != null && !photo.url().startsWith("urn:hype:card:");
	}

	record Request(String revision, List<View> views) {
		void verify(Studio.Job job) {
			if (!job.generationRevision().equals(revision)) throw new ResponseStatusException(HttpStatus.CONFLICT);
			var cuts = job.script().cuts();
			if (views == null || views.isEmpty() || views.size() > cuts.size())
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			int last = -1;
			for (var view : views) {
				if (view == null || !view.valid() || view.index() <= last || view.index() >= cuts.size()
						|| !available(cuts.get(view.index()).photo()))
					throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
				last = view.index();
			}
		}
	}
}
