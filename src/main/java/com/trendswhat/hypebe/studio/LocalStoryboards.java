package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Review a local script, then explicitly compile the selected images only on request. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalStoryboards {
	private final LocalArtwork artwork;
	private final LocalMovie movie;
	private final StudioFiles files;
	private final StudioTranscodeSlots slots;
	private final LocalProjects projects;
	private final FlowRepository flows;
	private final LocalRenditions renditions;
	private final LocalMusic music;

	LocalStoryboards(LocalArtwork artwork, LocalMovie movie, StudioFiles files, StudioTranscodeSlots slots,
			LocalProjects projects, FlowRepository flows, LocalRenditions renditions, LocalMusic music) {
		this.renditions = renditions;
		this.music = music;
		this.artwork = artwork;
		this.movie = movie;
		this.files = files;
		this.slots = slots;
		this.projects = projects;
		this.flows = flows;
	}

	Studio.Job source(Studio.Job job) { return renditions.source(job); }

	boolean instrumentalAvailable() { return music.installed(); }

	void create(Studio.Job job, long owner, Studio.Selection input) {
		var flow = flows.findByIdAndOwner(job.id(), owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var selected = input.savedCard(flow.ideas());
		var route = verifiedRoute(selected, input.itinerary());
		var revised = forRoute(selected, route);
		var selection = new Studio.Selection(input.kind(), revised.title(), revised.hook(), input.audioMode(), route, input.direction());
		var script = resolve(job.id(), LocalMusic.withPreset(draft(revised, selection), selection));
		projects.draft(job, owner, flow, selection, script);
	}

	static List<String> approvedRoute(FlowIdeas.Idea idea, List<String> request) {
		var allowed = idea.treatment() == null ? idea.itinerary() : idea.treatment().choices();
		var route = request.isEmpty() ? idea.itinerary() : request;
		if (!allowed.containsAll(route) || route.size() != idea.itinerary().size() || route.stream().distinct().count() != route.size())
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		return route;
	}

	static List<String> verifiedRoute(FlowIdeas.Idea idea, List<String> request) {
		var route = approvedRoute(idea, request);
		if (route.size() < Studio.MIN_CUTS && !hasSequence(idea, route))
			return List.of("첫 장면", "여행의 시작", "가장 기억나는 순간", "마지막 풍경");
		return route;
	}

	private static boolean hasSequence(FlowIdeas.Idea idea, List<String> route) {
		return !route.isEmpty() && route.size() < Studio.MIN_CUTS && idea.treatment() != null
				&& idea.treatment().sequence().size() == 4;
	}

	// The original title and hook identify the saved choice. Only use the verified route for the editor.
	static FlowIdeas.Idea forRoute(FlowIdeas.Idea idea, List<String> route) {
		var original = idea.itinerary();
		if (idea.treatment() == null || original.size() != route.size() || route.isEmpty() || original.equals(route)) return idea;
		var treatment = idea.treatment();
		var hook = idea.hook().replace(original.getFirst(), route.getFirst());
		if (hasSequence(idea, route)) {
			var sequence = new ArrayList<FlowIdeas.Shot>();
			int shotsPerPlace = treatment.sequence().size() / route.size();
			for (int i = 0; i < route.size(); i++) {
				int previous = original.indexOf(route.get(i));
				int start = i * shotsPerPlace;
				if (previous >= 0) {
					int previousStart = previous * shotsPerPlace;
					sequence.addAll(treatment.sequence().subList(previousStart, previousStart + shotsPerPlace));
				} else {
					sequence.addAll(REPLACEMENT_SHOTS.subList(start, start + shotsPerPlace));
				}
			}
			hook = route.getFirst() + " · " + sequence.getFirst().scene();
			treatment = new FlowIdeas.Treatment(treatment.style(), treatment.transition(), treatment.reason(),
					treatment.choices(), treatment.photos(), treatment.placeholders(), treatment.shots(), sequence);
		} else if (!original.getFirst().equals(route.getFirst()) && idea.hook().startsWith(original.getFirst() + " · ")) {
			hook = route.getFirst() + " · " + REPLACEMENT_SHOTS.getFirst().scene();
		}
		var title = idea.title();
		var focus = !route.getFirst().equals(original.getFirst()) ? route.getFirst()
				: !route.getLast().equals(original.getLast()) ? route.getLast() : null;
		if (focus != null) title = limit(focus + " · " + idea.treatment().style(), 100);
		var lyrics = idea.lyrics();
		if (lyrics != null) {
			var lines = lyrics.lines().stream().map(line -> {
				for (int i = 0; i < original.size(); i++) {
					if (line.startsWith(original.get(i))) return route.get(i) + line.substring(original.get(i).length());
				}
				return line;
			}).toList();
			lyrics = new FlowIdeas.Lyrics(title, lyrics.genre(), lines);
		}
		return new FlowIdeas.Idea(idea.kind(), idea.topic(), title, hook, lyrics, route, treatment);
	}

	private static final List<FlowIdeas.Shot> REPLACEMENT_SHOTS = List.of(
			new FlowIdeas.Shot("장소를 알아볼 수 있는 특징을 담아요.", "눈높이에서 천천히 시야를 넓혀요."),
			new FlowIdeas.Shot("표면의 질감이나 무늬를 가까이 담아요.", "가까이 다가가 화면을 잠시 고정해요."),
			new FlowIdeas.Shot("빛이나 색이 달라지는 부분을 찾아요.", "시선을 한 지점에 두고 짧게 멈춰요."),
			new FlowIdeas.Shot("장소의 전체 모습을 한눈에 보여 주세요.", "천천히 물러나면서 마지막 2초에 여백을 남겨요."));

	static Studio.Script draft(FlowIdeas.Idea idea, Studio.Selection selection) {
		var places = selection.itinerary();
		var treatment = idea.treatment();
		// The editable itinerary holds unique places. A close-up plan has multiple shots per place.
		boolean closeUps = hasSequence(idea, places);
		var route = closeUps ? List.of(places.getFirst(), places.getFirst(), places.getLast(), places.getLast()) : places;
		var marks = route.size() == 4 ? List.of(0, 6, 14, 22, 30) : LocalMovie.boundaries(route.size());
		var style = treatment == null ? "" : treatment.style();
		var cuts = new ArrayList<Studio.Cut>();
		for (int i = 0; i < route.size(); i++) {
			String place = route.get(i);
			boolean last = i == route.size() - 1;
			var shot = closeUps ? treatment.sequence().get(i) : treatment == null ? null : treatment.shots().get(place);
			String scene = shot != null ? shot.scene() : switch (style) {
				case "걷는 사람의 시선" -> i == 0 ? "눈높이에서 시작해 시선이 향하는 방향을 보여 주세요."
						: last ? "발걸음을 멈추고 돌아본 풍경으로 마무리해요."
						: i == 1 ? "앞 장면의 선이나 색이 이어지는 부분을 찾아요." : "시선이 멈춘 곳에서 가장 작은 디테일을 잡아요.";
				case "빛과 여운" -> i == 0 ? "빛이 닿는 부분을 중심으로 시작해요."
						: last ? "가장 오래 기억하고 싶은 색에서 멈춰요."
						: i == 1 ? "그림자와 빛의 경계가 잘 드러나는 구도를 골라요." : "배경을 어둡게 두고 반사된 빛을 가까이 담아요.";
				default -> i == 0 ? "먼저 눈길이 가는 한 가지를 골라요."
						: last ? "장소의 전체 모습을 한눈에 보여 주세요."
						: i == 1 ? "표면의 질감과 무늬가 보이도록 가까이 잡아요." : "주변을 넓게 보여 주고 다음 장소와 닮은 모양을 찾아요.";
			};
			var motion = shot != null ? shot.motion() : i == 0 ? idea.hook() : last ? "마지막 2초 동안 여백을 남겨요."
					: i == 1 ? "첫 장면의 중심을 따라가다 화면을 잠시 고정해요."
					: treatment == null ? "천천히 확대하며 다음 장면으로 연결해요." : treatment.transition();
			if (selection.direction() != null)
				motion = directedMotion(selection.direction(), route, i, motion);
			cuts.add(new Studio.Cut(limit(place, 60), place, scene, motion, null, null,
					marks.get(i), marks.get(i + 1), false));
		}
		return new Studio.Script(limit(idea.title(), 100), null, List.copyOf(cuts));
	}

	private static final Pattern NUMBER = Pattern.compile("(?<![0-9])([1-8])\\s*(?:번|컷|장면)");
	private static final List<String> ORDINALS = List.of("첫", "두", "세", "네", "다섯", "여섯", "일곱", "여덟");
	private static final Pattern ORDINAL = Pattern.compile("(" + String.join("|", ORDINALS) + ")\\s*번째");

	private static int cueIndex(String text, List<String> route) {
		var number = NUMBER.matcher(text);
		if (number.find()) return Integer.parseInt(number.group(1)) - 1;
		var ordinal = ORDINAL.matcher(text);
		if (ordinal.find()) return ORDINALS.indexOf(ordinal.group(1));
		if (text.matches(".*(마지막|엔딩|마무리|끝\\s*(컷|장면)).*")) return route.size() - 1;
		if (text.matches(".*(첫|시작|오프닝).*")) return 0;
		for (int i = 0; i < route.size(); i++) {
			var place = route.get(i);
			if (text.contains(place) || (place.contains(" ") && text.contains(place.substring(place.indexOf(' ') + 1)))) return i;
		}
		return -1;
	}

	// A named or numbered cue goes only to its own shot. General notes stay on the
	// storyboard, with an unscoped camera instruction shared across the shots.
	private static String directedMotion(String direction, List<String> route, int index, String fallback) {
		var specific = new ArrayList<String>();
		var common = new ArrayList<String>();
		for (String part : direction.split("[,，.!?。;\\n]+|(?<=하고)\\s+")) {
			var text = part.strip();
			if (text.isEmpty()) continue;
			int target = cueIndex(text, route);
			if (target == index) specific.add(text);
			if (target < 0 && text.matches(".*(천천히|느리게|빠르게|가까이|넓게|움직|고정|줌|확대|축소|카메라|구도|속도).*"))
				common.add(text);
		}
		var instructions = specific.isEmpty() ? new ArrayList<>(List.of(fallback)) : specific;
		instructions.addAll(common);
		return limit(String.join(" · ", instructions), 550);
	}

	private static String limit(String value, int max) {
		if (value.length() <= max) return value;
		return value.substring(0, Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max);
	}

	Studio.Script resolve(UUID id, Studio.Script script) {
		try {
			return artwork.complete(id, script);
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Cannot prepare project images", error);
		}
	}

	boolean lookupEnabled() { return artwork.lookupEnabled(); }

	List<StudioReferences.Choice> choices(Studio.Job job, int index) throws IOException {
		return artwork.choices(job, index);
	}

	static String credit(Studio.Photo photo) {
		if (photo.origin() == Studio.PhotoOrigin.AI) return "OpenAI  ·  AI 생성 이미지";
		return photo.origin() == null && !photo.url().startsWith("urn:hype:card:")
				? limit(photo.credit() + "  ·  " + photo.license(), 44) : null;
	}

	static final class MusicFailure extends RuntimeException {
		MusicFailure(Throwable cause) { super(cause); }
	}

	private Path score(Studio.Job job) throws InterruptedException {
		try {
			if (job.selection().audioMode() != Studio.AudioMode.INSTRUMENTAL) throw new IOException("Unsupported music mode");
			var style = LocalMusic.withPreset(job.script(), job.selection()).musicStyle();
			var track = music.compose(style, false);
			var output = Files.createTempFile("hype-score-", ".mp3");
			try {
				return Files.write(output, track);
			} catch (IOException failed) {
				Files.deleteIfExists(output);
				throw failed;
			}
		} catch (IOException | RuntimeException failed) {
			throw new MusicFailure(failed);
		}
	}

	void render(Studio.Job job, long owner) {
		if (job.renderId() != null || job.publishedRenderId() != null) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			var shots = new ArrayList<LocalMovie.Shot>();
			for (var cut : job.script().cuts()) {
				var photo = cut.photo();
				if (photo == null) throw new ResponseStatusException(HttpStatus.CONFLICT);
				shots.add(new LocalMovie.Shot(files.photo(job.id(), shots.size(), photo), false,
						cut.endSecond() - cut.startSecond(), credit(photo)));
			}
			Path generated = job.usesGeneratedMusic() ? score(job) : null;
			try {
				var soundtrack = job.audioUpload() == null ? generated : files.audio(job.id(), job.audioUpload());
				movie.compose(job.id(), shots, soundtrack, EditorResolution.FHD,
						(ready, target) -> projects.finish(job, owner, ready, target));
			} finally {
				if (generated != null) Files.deleteIfExists(generated);
			}
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Check images and audio", error);
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			slots.release();
		}
	}
}
