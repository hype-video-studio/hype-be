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
import java.util.stream.Stream;
import com.trendswhat.hypebe.flow.service.TravelDestinations;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class PlacePhotos {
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
	private final org.springframework.web.client.RestClient web = StudioHttp.client(Duration.ofSeconds(7))
			.defaultHeader("User-Agent", "HypeStudio/1.0 (contact@trendswhat.com)").build();

	PlacePhotos(JdbcClient db, ObjectMapper json, TravelDestinations destinations, @Value("${DATA_GO_KR_SERVICE_KEY:}") String tourKey) {
		this.destinations = destinations;
		this.db = db;
		this.json = json;
		this.tourKey = URLDecoder.decode(tourKey, StandardCharsets.UTF_8);
	}

	Stream<Studio.Photo> candidates(String label) {
		var archive = PUBLIC_ARCHIVE.get(normalized(label));
		if (archive != null) return archive.stream();
		var place = destinations.place(label);
		var local = snapshot(place);
		return Stream.<Supplier<List<Studio.Photo>>>of(() -> local, () -> tourApi(place),
				() -> commons(place)).flatMap(source -> source.get().stream()).distinct();
	}

	private static Studio.Photo openArchivePhoto(String image, String source, String credit) {
		return new Studio.Photo(image, source, credit, "공공누리 제1유형", TOUR_LICENSE, null, null);
	}

	List<Studio.Photo> snapshot(String place) {
		var matches = snapshotMatches(normalized(place), "");
		var exact = matches.size() == 1 ? matches.getFirst() : List.<Studio.Photo>of();
		var parts = place.strip().split("\\s+", 2);
		if (parts.length == 2 && parts[0].matches("[가-힣]{2,12}")) {
			var region = "(^|[[:space:]])" + parts[0]
					+ "(특별자치시|특별자치도|특별시|광역시|시|군|구|도)?([[:space:]]|$)";
			var regional = snapshotMatches(normalized(parts[1]), region);
			if (regional.size() == 1) {
				return regional.getFirst();
			}
		}
		return exact;
	}

	private List<List<Studio.Photo>> snapshotMatches(String name, String region) {
		return db.sql("""
				SELECT content_id, image_url, image_license, images FROM tourism_places
				WHERE REPLACE(title, ' ', '') = :name
					AND (:region = '' OR REGEXP_LIKE(COALESCE(address, ''), :region))
				ORDER BY content_id LIMIT 2
				""").param("name", name).param("region", region).query(this::tourRow).list();
	}

	private List<Studio.Photo> tourRow(java.sql.ResultSet row, int index) throws java.sql.SQLException {
		long id = row.getLong("content_id");
		List<Studio.Photo> photos = new ArrayList<>();
		if ("Type1".equals(row.getString("image_license"))) tourPhoto(row.getString("image_url"), id).ifPresent(photos::add);
		var extra = row.getString("images");
		if (extra != null) photos.addAll(tourDetails(json.readTree(extra), id));
		return photos;
	}

	private List<Studio.Photo> tourApi(String place) {
		if (tourKey.isBlank()) return List.of();
		try {
			var results = new ArrayList<JsonNode>();
			for (var item : tourItems("searchKeyword2", "keyword", place)) {
				if (normalized(item.path("title").asText("")).equals(normalized(place))) results.add(item);
			}
			if (results.size() != 1) return List.of();
			var match = results.getFirst();
			long id = match.path("contentid").asLong(0);
			if (id <= 0) return List.of();
			var photos = new ArrayList<Studio.Photo>();
			if ("Type1".equals(match.path("cpyrhtDivCd").asText(""))) {
				tourPhoto(match.path("firstimage").asText(""), id).ifPresent(photos::add);
			}
			photos.addAll(tourDetails(tourItems("detailImage2", "contentId", Long.toString(id)), id));
			return photos;
		} catch (RestClientException ignored) {
			return List.of();
		}
	}

	private JsonNode tourItems(String operation, String parameter, String value) {
		var uri = UriComponentsBuilder.fromUriString("https://apis.data.go.kr/B551011/KorService2/" + operation)
				.queryParam("serviceKey", "{key}").queryParam(parameter, "{value}")
				.queryParam("MobileOS", "ETC").queryParam("MobileApp", "Hype")
				.queryParam("_type", "json").queryParam("numOfRows", 20);
		if (operation.equals("detailImage2")) uri.queryParam("imageYN", "Y").queryParam("subImageYN", "Y");
		var response = web.get().uri(uri.encode().buildAndExpand(tourKey, value).toUri()).retrieve().body(JsonNode.class);
		if (response == null) throw new RestClientException("Empty TourAPI response");
		return response.path("response").path("body").path("items").path("item");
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

	private List<Studio.Photo> commons(String place) {
		var photos = new ArrayList<Studio.Photo>();
		String searchName = place;
		var names = new LinkedHashSet<String>();
		names.add(normalized(place));
		String category = "";
		try {
			var page = wikipediaPage(place.matches(".*[가-힣].*") ? "ko.wikipedia.org" : "en.wikipedia.org", place);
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
				} catch (RestClientException ignored) { }
			}
			var file = page.path("pageimage").asText("");
			if (!file.isBlank()) {
				var uri = commonsQuery().queryParam("titles", "{file}")
						.encode().buildAndExpand("File:" + file).toUri();
				licensedCommonsPhoto(fetch(uri)).ifPresent(photos::add);
			}
		} catch (RestClientException ignored) { }
		try {
			photos.addAll(searchCommons(searchName, names, category));
		} catch (RestClientException ignored) { }
		return photos;
	}

	private JsonNode wikidata(String item) {
		var uri = UriComponentsBuilder.fromUriString("https://www.wikidata.org/w/api.php")
				.queryParam("action", "wbgetentities").queryParam("format", "json")
				.queryParam("ids", item).queryParam("props", "aliases|sitelinks")
				.queryParam("languages", "en|ko").queryParam("sitefilter", "commonswiki")
				.encode().build().toUri();
		var data = web.get().uri(uri).retrieve().body(JsonNode.class);
		if (data == null) throw new RestClientException("Empty Wikidata response");
		return data.path("entities").path(item);
	}

	private List<Studio.Photo> searchCommons(String place, Set<String> names, String category) {
		if (normalized(place).length() < 3) return List.of();
		var query = commonsQuery()
				.queryParam("generator", "search").queryParam("gsrsearch", "{query}")
				.queryParam("gsrnamespace", 6).queryParam("gsrlimit", 30);
		if (!category.isBlank()) query.replaceQueryParam("prop", "imageinfo|categories")
				.queryParam("clcategories", "{category}").queryParam("cllimit", "max");
		var uri = query.encode().buildAndExpand(java.util.Map.of("query", "\"" + place.replace("\"", "") + "\"",
				"category", category)).toUri();
		var data = web.get().uri(uri).retrieve().body(JsonNode.class);
		var photos = new ArrayList<Studio.Photo>();
		if (data == null) return photos;
		for (var file : data.path("query").path("pages")) {
			var info = file.path("imageinfo").path(0);
			var name = normalized(file.path("title").asText("").replaceFirst("^File:", "").replace('_', ' '));
			var description = normalized(plain(value(info.path("extmetadata"), "ImageDescription")));
			boolean named = names.stream().filter(alias -> alias.length() >= 3).anyMatch(name::contains);
			boolean described = names.stream().filter(alias -> alias.length() >= 3).anyMatch(description::contains);
			boolean exactCategory = !category.isBlank() && file.path("categories").size() > 0;
			if (!described || (!named && !exactCategory)) continue;
			licensedCommonsPhoto(file).ifPresent(photos::add);
		}
		return photos;
	}

	private static UriComponentsBuilder commonsQuery() {
		return UriComponentsBuilder.fromUriString("https://commons.wikimedia.org/w/api.php")
				.queryParam("action", "query").queryParam("format", "json").queryParam("formatversion", 2)
				.queryParam("prop", "imageinfo").queryParam("iiprop", "url|mime|extmetadata")
				.queryParam("iiextmetadatafilter", "Artist|License|LicenseShortName|ImageDescription")
				.queryParam("iiurlwidth", 1280);
	}

	private Optional<Studio.Photo> licensedCommonsPhoto(JsonNode file) {
		var info = file.path("imageinfo").path(0);
		var metadata = info.path("extmetadata");
		var license = value(metadata, "License");
		var author = plain(value(metadata, "Artist"));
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
		return page.path("pageprops").has("disambiguation") ? tools.jackson.databind.node.MissingNode.getInstance() : page;
	}

	private JsonNode fetch(URI uri) {
		var data = web.get().uri(uri).retrieve().body(JsonNode.class);
		if (data == null) throw new RestClientException("Empty photo response");
		return data.path("query").path("pages").path(0);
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
