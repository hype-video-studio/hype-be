package com.trendswhat.hypebe.studio;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import com.trendswhat.hypebe.flow.service.TravelDestinations;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class PlacePhotos {
	private static final Pattern ANNOTATIONS = Pattern.compile("\\s*(?:\\[[^\\]]*\\]|\\([^)]*\\))");
	private static final String TOUR_LICENSE = "https://www.kogl.or.kr/info/licenseType1.do";
	private static final Set<String> TOUR_HOSTS = Set.of("tong.visitkorea.or.kr");
	private static final Set<String> WIKI_HOSTS = Set.of("upload.wikimedia.org", "thumb.wikimedia.org");
	private static final Set<String> COMMONS_LICENSES = Set.of("cc-by-3.0", "cc-by-4.0", "cc-zero", "cc0");
	private static final Map<String, List<Studio.Photo>> PUBLIC_ARCHIVE = Map.of(
			"광화문광장터널분수", List.of(openArchivePhoto(
					"https://archive.visitseoul.net/upload/encoding/image/2025/08//3daf670136d247598f20b695bf195388.jpg",
					"https://archive.visitseoul.net/ko/contents/ARP008441", "서울관광재단")),
			"광화문광장세종대왕동상", List.of(openArchivePhoto(
					"https://archive.visitseoul.net/upload/encoding/image/2022/11//4a6f54d19f454729b73198700eda7ae2.jpg",
					"https://archive.visitseoul.net/ko/contents/ARP0063t1", "서울관광재단")),
			"경복궁근정전", List.of(openArchivePhoto(
					"https://www.kogl.or.kr/upload_recommend/thumb_V/"
							+ "%ED%82%A4%EC%9B%8C%EB%93%9C%20%EC%A0%80%EC%9E%91%EB%AC%BC/%EB%AC%B8%ED%99%94%EC%9E%AC%EC%B2%AD/"
							+ "%EC%A1%B0%EC%84%A0%EC%A1%B0%EC%99%95%EC%A1%B0%EA%B6%81%20%EC%A4%91%EC%9A%94%EA%B1%B4%EC%B6%95%EB%AC%BC%EC%A7%80%EC%A0%95%EC%A1%B0%EC%82%AC%EC%84%9C/"
							+ "0254_%EA%B2%BD%EB%B3%B5%EA%B6%81%20%EA%B7%BC%EC%A0%95%EC%A0%84%20%28%EC%B8%A1%EB%A9%B4%EA%B4%80%29.jpg",
					"https://www.kogl.or.kr/recommend/recommendDivView.do?division=img&recommendIdx=50535", "국가유산청")));
	private final JdbcClient db;
	private final TravelDestinations destinations;
	private final String tourKey;
	private final ObjectMapper json;
	private final RestClient web;

	@Autowired
	PlacePhotos(JdbcClient db, ObjectMapper json, TravelDestinations destinations, @Value("${DATA_GO_KR_SERVICE_KEY:}") String tourKey) {
		this(db, json, destinations, tourKey, StudioHttp.client(Duration.ofSeconds(7))
				.defaultHeader("User-Agent", "HypeStudio/1.0 (contact@trendswhat.com)").build());
	}

	PlacePhotos(JdbcClient db, ObjectMapper json, TravelDestinations destinations, String tourKey, RestClient web) {
		this.destinations = destinations;
		this.db = db;
		this.json = json;
		this.tourKey = URLDecoder.decode(tourKey, StandardCharsets.UTF_8);
		this.web = web;
	}

	Stream<Studio.Photo> candidates(String label) {
		var archive = PUBLIC_ARCHIVE.get(normalized(label));
		if (archive != null) return archive.stream();
		return realPhotos(destinations.place(label), () -> {});
	}

	Stream<Studio.Photo> candidates(String label, ShotLight light) {
		return realPhotos(destinations.place(label), light, () -> {});
	}

	/** Called with a destination already verified by the workflow. Sources run as their results are needed. */
	Stream<Studio.Photo> realPhotos(String verifiedName, Runnable markFailure) {
		return realPhotos(verifiedName, ShotLight.ANY, markFailure);
	}

	Stream<Studio.Photo> realPhotos(String verifiedName, ShotLight light, Runnable markFailure) {
		var archive = PUBLIC_ARCHIVE.getOrDefault(normalized(verifiedName), List.of());
		// Leave room in the 16-file preview budget for the time-specific search, even when
		// a single source contains dozens of daytime views. Each query is only run on demand.
		var commons = new CommonsLookup(verifiedName, markFailure);
		var sources = Stream.<Supplier<List<Studio.Photo>>>of(() -> archive,
				() -> snapshotOrReport(verifiedName, markFailure),
				() -> tourApi(verifiedName, markFailure));
		var primary = sources.flatMap(source -> source.get().stream().limit(light.specified() ? 5 : 16));
		var web = Stream.<Supplier<List<Studio.Photo>>>of(() -> commons.atTime(light), commons::remaining)
				.flatMap(source -> source.get().stream());
		return Stream.concat(primary, web).distinct();
	}

	private List<Studio.Photo> snapshotOrReport(String name, Runnable markFailure) {
		try {
			return snapshot(name);
		} catch (DataAccessException | JacksonException unavailable) {
			markFailure.run();
			return List.of();
		}
	}

	private static Studio.Photo openArchivePhoto(String image, String source, String credit) {
		return new Studio.Photo(image, source, credit, "공공누리 제1유형", TOUR_LICENSE, null, null);
	}

	List<Studio.Photo> snapshot(String place) {
		var matches = snapshotMatches(normalized(place), "", false);
		if (!matches.isEmpty()) return unique(matches);
		var regional = RegionalName.from(place);
		if (regional != null) {
			matches = snapshotMatches(normalized(regional.name()), regional.addressPattern(), false);
			if (!matches.isEmpty()) return unique(matches);
			matches = snapshotMatches(normalized(baseName(regional.name())), regional.addressPattern(), true);
			if (!matches.isEmpty()) return unique(matches);
		}
		return unique(snapshotMatches(normalized(baseName(place)), "", true));
	}

	private static List<Studio.Photo> unique(List<List<Studio.Photo>> matches) {
		return matches.size() == 1 ? matches.getFirst() : List.of();
	}

	private List<List<Studio.Photo>> snapshotMatches(String name, String region, boolean ignoreAnnotations) {
		return db.sql("""
				SELECT content_id, image_url, image_license, images FROM tourism_places
				WHERE REPLACE(CASE WHEN :ignoreAnnotations THEN REGEXP_REPLACE(title, :annotations, '') ELSE title END,
					' ', '') = :name
					AND (:region = '' OR REGEXP_LIKE(COALESCE(address, ''), :region))
				ORDER BY content_id LIMIT 2
				""").param("name", name).param("region", region).param("ignoreAnnotations", ignoreAnnotations)
				.param("annotations", ANNOTATIONS.pattern()).query(this::tourRow).list();
	}

	private static String baseName(String place) {
		return ANNOTATIONS.matcher(place).replaceAll("").strip();
	}

	private record RegionalName(String area, String name) {
		static RegionalName from(String label) {
			var parts = label.strip().split("\\s+", 2);
			return parts.length == 2 && parts[0].matches("[가-힣]{2,12}") ? new RegionalName(parts[0], parts[1]) : null;
		}

		String addressPattern() {
			return "(^|\\s)" + area
					+ "(통합특별시|특별자치시|특별자치도|특별시|광역시|시|군|구|도)?(\\s|$)";
		}
	}

	private List<Studio.Photo> tourRow(java.sql.ResultSet row, int index) throws java.sql.SQLException {
		long id = row.getLong("content_id");
		List<Studio.Photo> photos = new ArrayList<>();
		if ("Type1".equals(row.getString("image_license"))) tourPhoto(row.getString("image_url"), id).ifPresent(photos::add);
		var extra = row.getString("images");
		if (extra != null) photos.addAll(tourDetails(json.readTree(extra), id));
		return photos;
	}

	private List<Studio.Photo> tourApi(String place, Runnable markFailure) {
		if (tourKey.isBlank()) return List.of();
		var photos = new ArrayList<Studio.Photo>();
		try {
			var regional = RegionalName.from(place);
			var results = matchingTourItems(place, place, null);
			if (results.isEmpty() && regional != null) {
				results = matchingTourItems(baseName(regional.name()), regional.name(), regional);
			}
			if (results.isEmpty() && !baseName(place).equals(place)) {
				results = matchingTourItems(baseName(place), place, null);
			}
			if (results.size() != 1) return photos;
			var match = results.getFirst();
			long id = match.path("contentid").asLong(0);
			if (id <= 0) throw new RestClientException("Invalid TourAPI place id");
			if ("Type1".equals(match.path("cpyrhtDivCd").asText(""))) {
				tourPhoto(match.path("firstimage").asText(""), id).ifPresent(photos::add);
			}
			photos.addAll(tourDetails(tourItems("detailImage2", "contentId", Long.toString(id)), id));
		} catch (RestClientException unavailable) {
			markFailure.run();
		}
		return photos;
	}

	private List<JsonNode> matchingTourItems(String keyword, String name, RegionalName regional) {
		var exact = new ArrayList<JsonNode>();
		var aliases = new ArrayList<JsonNode>();
		var address = regional == null ? null : Pattern.compile(regional.addressPattern());
		for (var item : tourItems("searchKeyword2", "keyword", keyword)) {
			if (address != null && !address.matcher(item.path("addr1").asText("")).find()) continue;
			var title = item.path("title").asText("");
			if (normalized(title).equals(normalized(name))) exact.add(item);
			else if (normalized(baseName(title)).equals(normalized(baseName(name)))) aliases.add(item);
		}
		return exact.isEmpty() ? aliases : exact;
	}

	private JsonNode tourItems(String operation, String parameter, String value) {
		var uri = UriComponentsBuilder.fromUriString("https://apis.data.go.kr/B551011/KorService2/" + operation)
				.queryParam("serviceKey", "{key}").queryParam(parameter, "{value}")
				.queryParam("MobileOS", "ETC").queryParam("MobileApp", "Hype")
				.queryParam("_type", "json").queryParam("numOfRows", 100);
		if (operation.equals("detailImage2")) uri.queryParam("imageYN", "Y").queryParam("subImageYN", "Y");
		var response = web.get().uri(uri.encode().buildAndExpand(tourKey, value).toUri()).retrieve().body(JsonNode.class);
		if (response == null) throw new RestClientException("Empty TourAPI response");
		var envelope = response.path("response");
		var code = envelope.path("header").path("resultCode").asText("");
		if (!Set.of("0", "00", "0000").contains(code)) throw new RestClientException("TourAPI reported an error");
		var body = envelope.path("body");
		var items = body.path("items").path("item");
		var total = body.path("totalCount").asInt(-1);
		if (total == 0) return items;
		if (!items.isArray() || total < 0 || (operation.equals("searchKeyword2") && items.size() < total))
			throw new RestClientException("Incomplete TourAPI results");
		return items;
	}

	private static List<Studio.Photo> tourDetails(JsonNode results, long id) {
		var photos = new ArrayList<Studio.Photo>();
		for (var photo : results) {
			if ("Type1".equals(photo.path("cpyrhtDivCd").asText(""))) {
				tourPhoto(photo.path("originimgurl").asText(""), id).ifPresent(photos::add);
			}
		}
		return photos;
	}

	/** One verified place per lookup. Do not fetch a broad search or page photo after an early match. */
	private final class CommonsLookup {
		private final String place;
		private final Runnable markFailure;
		private final Set<String> names = new LinkedHashSet<>();
		private String searchName;
		private String category = "";
		private JsonNode page;
		private boolean timedResult;

		CommonsLookup(String place, Runnable markFailure) {
			this.place = place;
			this.markFailure = markFailure;
			this.searchName = place;
			names.add(normalized(place));
		}

		List<Studio.Photo> atTime(ShotLight light) {
			try {
				var host = place.matches(".*[가-힣].*") ? "ko.wikipedia.org" : "en.wikipedia.org";
				page = wikipediaPage(host, place);
				if (page.isMissingNode() && !baseName(place).equals(place))
					page = wikipediaPage(host, baseName(place));
				searchName = page.path("langlinks").path(0).path("title").asText(place);
				names.add(normalized(searchName));
				names.add(normalized(page.path("title").asText("")));
				var item = page.path("pageprops").path("wikibase_item").asText("");
				if (item.matches("Q[0-9]+")) {
					try {
						var entity = wikidata(item);
						for (var aliases : entity.path("aliases")) {
							for (var alias : aliases) names.add(normalized(alias.path("value").asText("")));
						}
						var commonsTitle = entity.path("sitelinks").path("commonswiki").path("title").asText("");
						if (!commonsTitle.isBlank()) category = commonsTitle.startsWith("Category:")
								? commonsTitle : "Category:" + commonsTitle;
					} catch (RestClientException unavailable) { markFailure.run(); }
				}
			} catch (RestClientException unavailable) { markFailure.run(); }
			if (!light.specified()) return List.of();
			try {
				var timed = searchCommons(searchName, names, category, "", light.name().toLowerCase(java.util.Locale.ROOT));
				timedResult = !timed.isEmpty();
				return timed;
			} catch (RestClientException unavailable) {
				markFailure.run();
				return List.of();
			}
		}

		List<Studio.Photo> remaining() {
			var photos = new ArrayList<Studio.Photo>();
			var file = page == null ? "" : page.path("pageimage").asText("");
			if (!file.isBlank()) {
				try {
					var uri = commonsQuery().queryParam("titles", "{file}")
							.encode().buildAndExpand("File:" + file).toUri();
					licensedCommonsPhoto(fetch(uri)).ifPresent(photos::add);
				} catch (RestClientException unavailable) { markFailure.run(); }
			}
			try {
				photos.addAll(searchCommons(searchName, names, category, "", ""));
				var regional = RegionalName.from(place);
				if (!timedResult && photos.isEmpty() && regional != null) {
					var name = baseName(regional.name());
					photos.addAll(searchCommons(name, Set.of(normalized(name)), "", regional.area(), ""));
				}
			} catch (RestClientException unavailable) { markFailure.run(); }
			return photos;
		}
	}

	private JsonNode wikidata(String item) {
		var uri = UriComponentsBuilder.fromUriString("https://www.wikidata.org/w/api.php")
				.queryParam("action", "wbgetentities").queryParam("format", "json")
				.queryParam("ids", item).queryParam("props", "aliases|sitelinks")
				.queryParam("languages", "en|ko").queryParam("sitefilter", "commonswiki")
				.encode().build().toUri();
		var entity = mediaWiki(uri).path("entities").path(item);
		if (entity.isMissingNode()) throw new RestClientException("Invalid Wikidata response");
		return entity;
	}

	private List<Studio.Photo> searchCommons(String place, Set<String> names, String category, String locality, String lighting) {
		if (normalized(place).length() < 3) return List.of();
		var query = commonsQuery()
				.queryParam("generator", "search").queryParam("gsrsearch", "{query}")
				.queryParam("gsrnamespace", 6).queryParam("gsrlimit", 30);
		if (!category.isBlank()) query.replaceQueryParam("prop", "imageinfo|categories")
				.queryParam("clcategories", "{category}").queryParam("cllimit", "max");
		var terms = "\"" + place.replace("\"", "") + "\"";
		if (!locality.isBlank()) terms += " \"" + locality + "\"";
		if (!lighting.isBlank()) terms += " " + lighting;
		var uri = query.encode().buildAndExpand(Map.of("query", terms, "category", category)).toUri();
		JsonNode data;
		boolean byCategory = false;
		try {
			data = mediaWiki(uri);
		} catch (SearchBusy unavailable) {
			// Commons full-text search can report an outage inside an HTTP 200 response.
			// Its file index and exact Wikidata category are independent of the search engine.
			byCategory = !category.isBlank();
			var alternate = byCategory
					? commonsQuery().queryParam("generator", "categorymembers").queryParam("gcmtitle", "{term}")
							.queryParam("gcmtype", "file").queryParam("gcmlimit", 30)
					: commonsQuery().queryParam("generator", "allpages").queryParam("gapnamespace", 6)
							.queryParam("gapprefix", "{term}").queryParam("gaplimit", 30);
			data = mediaWiki(alternate.encode().buildAndExpand(byCategory ? category : place).toUri());
		}
		var photos = new ArrayList<Studio.Photo>();
		for (var file : data.path("query").path("pages")) {
			var info = file.path("imageinfo").path(0);
			var name = normalized(file.path("title").asText("").replaceFirst("^File:", "").replace('_', ' '));
			var description = normalized(plain(value(info.path("extmetadata"), "ImageDescription")));
			boolean named = names.stream().filter(alias -> alias.length() >= 3).anyMatch(name::contains);
			boolean described = names.stream().filter(alias -> alias.length() >= 3).anyMatch(description::contains);
			boolean exactCategory = byCategory || (!category.isBlank() && file.path("categories").size() > 0);
			if (!locality.isBlank() && !description.contains(normalized(locality))) continue;
			if (!described || (!named && !exactCategory)) continue;
			licensedCommonsPhoto(file).ifPresent(photos::add);
		}
		return photos;
	}

	private static UriComponentsBuilder commonsQuery() {
		return UriComponentsBuilder.fromUriString("https://commons.wikimedia.org/w/api.php")
				.queryParam("action", "query").queryParam("format", "json").queryParam("formatversion", 2)
				.queryParam("prop", "imageinfo").queryParam("iiprop", "url|mime|user|extmetadata")
				.queryParam("iiextmetadatafilter", "Artist|License|LicenseShortName|ImageDescription")
				.queryParam("iiurlwidth", 1280);
	}

	private Optional<Studio.Photo> licensedCommonsPhoto(JsonNode file) {
		var info = file.path("imageinfo").path(0);
		var metadata = info.path("extmetadata");
		var license = value(metadata, "License");
		var author = plain(value(metadata, "Artist"));
		if (Set.of("본인 촬영", "직접 촬영", "자작", "own work", "self").contains(author.toLowerCase(java.util.Locale.ROOT))) {
			author = plain(info.path("user").asText(""));
		}
		var image = info.path("thumburl").asText(info.path("url").asText("")).split("\\?", 2)[0];
		var source = info.path("descriptionurl").asText("");
		var mime = info.path("mime").asText("");
		if (!COMMONS_LICENSES.contains(license) || author.isBlank() || author.length() > 100
				|| !Set.of("image/jpeg", "image/png").contains(mime) || !allowed(image, WIKI_HOSTS)
				|| !allowed(source, Set.of("commons.wikimedia.org"))) return Optional.empty();
		var licenseUrl = switch (license) {
			case "cc-by-3.0" -> "https://creativecommons.org/licenses/by/3.0/";
			case "cc-by-4.0" -> "https://creativecommons.org/licenses/by/4.0/";
			default -> "https://creativecommons.org/publicdomain/zero/1.0/";
		};
		return Optional.of(new Studio.Photo(image, source, author, value(metadata, "LicenseShortName"), licenseUrl, null, null));
	}

	private JsonNode wikipediaPage(String host, String place) {
		var uri = UriComponentsBuilder.fromUriString("https://" + host + "/w/api.php")
				.queryParam("action", "query").queryParam("format", "json").queryParam("formatversion", 2)
				.queryParam("prop", "pageimages|pageprops|langlinks").queryParam("piprop", "name")
				.queryParam("redirects", 1).queryParam("lllang", "en")
				.queryParam("pilicense", "free").queryParam("titles", "{title}")
				.encode().buildAndExpand(place).toUri();
		var page = fetch(uri);
		if (page.has("missing") || page.path("pageprops").has("disambiguation")
				|| !normalized(place).equals(normalized(page.path("title").asText(""))))
			return tools.jackson.databind.node.MissingNode.getInstance();
		return page;
	}

	private JsonNode fetch(URI uri) {
		var pages = mediaWiki(uri).path("query").path("pages");
		if (!pages.isArray() || pages.isEmpty()) throw new RestClientException("Invalid photo page response");
		return pages.path(0);
	}

	private static final class SearchBusy extends RestClientException {
		SearchBusy() { super("Commons search busy"); }
	}

	private JsonNode mediaWiki(URI uri) {
		var data = web.get().uri(uri).retrieve().body(JsonNode.class);
		if (data != null && "cirrussearch-too-busy-error".equals(data.path("error").path("code").asText("")))
			throw new SearchBusy();
		if (data == null || !data.isObject() || data.has("error")
				|| !(data.has("query") || data.has("entities") || data.path("batchcomplete").asBoolean(false)))
			throw new RestClientException("Photo source reported an error");
		return data;
	}

	private static Optional<Studio.Photo> tourPhoto(String url, long id) {
		if (url == null || url.isBlank()) return Optional.empty();
		var https = url.replaceFirst("^http://", "https://");
		return allowed(https, TOUR_HOSTS)
				? Optional.of(new Studio.Photo(https, https, "한국관광공사", "공공누리 제1유형", TOUR_LICENSE, id, null))
				: Optional.empty();
	}

	static boolean allowedDownload(String url) {
		return allowed(url, TOUR_HOSTS) || allowed(url, WIKI_HOSTS)
				|| PUBLIC_ARCHIVE.values().stream().flatMap(List::stream).anyMatch(photo -> photo.url().equals(url));
	}

	static boolean allowed(String url, Set<String> hosts) {
		try {
			var uri = URI.create(url);
			return "https".equals(uri.getScheme()) && uri.getHost() != null && hosts.contains(uri.getHost())
					&& uri.getUserInfo() == null && uri.getPort() == -1;
		} catch (IllegalArgumentException ignored) {
			return false;
		}
	}

	private static String normalized(String title) {
		return title.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
	}

	private static String value(JsonNode metadata, String field) {
		return metadata.path(field).path("value").asText("");
	}

	private static String plain(String text) {
		return HtmlUtils.htmlUnescape(text.replaceAll("<[^>]*>", "")).replaceAll("\\s+", " ").strip();
	}
}
