package com.trendswhat.hypebe.studio.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.service.LocalPlaces;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.ReferenceImageGenerator;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalPhotoWorkerTest {
	@TempDir Path storage;
	private final UUID id = UUID.randomUUID();
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final TravelDestinations destinations = mock(TravelDestinations.class);
	private final PlacePhotos photos = mock(PlacePhotos.class);
	private final StudioFiles files = spy(new StudioFiles());
	private final ReferenceImageGenerator images = mock(ReferenceImageGenerator.class);
	private final StudioReferences references = new StudioReferences(photos, files, new ObjectMapper(), images);
	private final LocalPhotoWorker worker = new LocalPhotoWorker(jobs, destinations, photos, files, references, mock(StudioProviders.class), mock(LocalArtwork.class));
	private final Studio.Photo actual = new Studio.Photo("https://tong.visitkorea.or.kr/test.jpg", null, "한국관광공사", "공공누리 제1유형");

	@BeforeEach
	void setup() throws Exception {
		ReflectionTestUtils.setField(files, "root", storage);
		when(destinations.place(anyString())).thenAnswer(call -> call.getArgument(0));
		when(photos.realPhotos(anyString(), any())).thenAnswer(call -> Stream.empty());
		when(images.available()).thenReturn(true);
		when(images.id()).thenReturn("fixture");
		when(images.generate(any())).thenReturn(StudioPhotoLinksTest.sample(320, 480).readAllBytes());
		when(jobs.reserveLocalImages(any())).thenReturn(true);
		when(jobs.checkpointScript(any(), any(), anyString())).thenReturn(true);
	}

	@Test void queuesGapsWithoutProducingCardsOrReplacingUserImages() throws Exception {
		var gallery = mock(LocalPlaces.class);
		when(gallery.find(anyString())).thenReturn(Optional.empty());
		var artwork = new LocalArtwork(gallery, files);
		ReflectionTestUtils.setField(artwork, "lookup", true);
		var upload = files.saveLocalPhoto(id, StudioPhotoLinksTest.sample(300, 400), Studio.PhotoOrigin.UPLOAD, null);
		var result = artwork.complete(id, pending(cut("경주", 0).withPhoto(upload), cut("감포", 1)).script());
		assertEquals(upload, result.cuts().getFirst().photo());
		assertNull(result.cuts().getLast().photo());
		verifyNoInteractions(photos);
		verify(images, never()).generate(any());
	}

	@Test void searchesEveryRealPhotoBeforeGeneratingGapsAndRestoresCacheOnRetry() throws Exception {
		var upload = files.saveLocalPhoto(id, StudioPhotoLinksTest.sample(300, 400), Studio.PhotoOrigin.UPLOAD, null);
		var missing = cut("옥산 세심마을", 1);
		var job = pending(cut("첨성대", 0).withPhoto(upload), missing, cut("월정교", 2));
		when(jobs.claimLocalPhotos()).thenReturn(Optional.of(job));
		when(photos.realPhotos(eq("월정교"), any())).thenAnswer(c -> Stream.of(actual));
		doReturn(true).when(files).savePhoto(id, actual);
		doReturn("verified").when(files).photoFingerprint(id, actual);
		worker.work();
		var order = inOrder(photos, jobs, images);
		// Both independently scheduled lookups must precede the first billable call.
		order.verify(photos, times(2)).realPhotos(anyString(), any());
		verify(photos).realPhotos(eq(missing.place()), any());
		verify(photos).realPhotos(eq("월정교"), any());
		order.verify(jobs).checkpointScript(eq(job), any(), eq("PHOTO_LOOKUP"));
		order.verify(jobs).reserveLocalImages(job);
		order.verify(jobs).checkpointScript(eq(job), any(), eq("IMAGE_SUBMITTING"));
		order.verify(images).generate(missing);
		var result = finished(job, null);
		assertEquals(upload, result.cuts().getFirst().photo());
		assertEquals(Studio.PhotoOrigin.AI, result.cuts().get(1).photo().origin());
		assertEquals(actual.url(), result.cuts().getLast().photo().url());
		worker.prepare(job);
		verify(photos, never()).realPhotos(eq("첨성대"), any());
		verify(images, times(1)).generate(any());
		verify(jobs, times(1)).reserveLocalImages(job);
	}

	@Test void neverUsesUnregisteredTextOrFailedSearchesAsPrompts() {
		when(destinations.place("개인 메모")).thenThrow(new TravelDestination.Required());
		when(photos.realPhotos(eq("검색 장애"), any())).thenAnswer(c -> {
			c.<Runnable>getArgument(1).run();
			return Stream.empty();
		});
		when(photos.realPhotos(eq("사진 다운로드 실패"), any())).thenAnswer(c -> Stream.of(actual));
		doReturn(false).when(files).savePhoto(id, actual);
		var job = pending(cut("개인 메모", 0), cut("검색 장애", 1), cut("사진 다운로드 실패", 2));
		worker.prepare(job);
		assertTrue(finished(job, "PHOTO_LOOKUP_FAILED").cuts().stream().allMatch(c -> c.photo() == null));
		verify(photos, never()).realPhotos(eq("개인 메모"), any());
		verify(images, never()).generate(any());
		verify(jobs, never()).reserveLocalImages(any());
	}

	@Test void sharesLinkedPhotosAndNeedsOnlyOneCall() {
		var first = cut("월정교", 0);
		var linked = new Studio.Cut("다음", "월정교", "난간", "근접", null, null, 10, 20, true);
		var job = pending(first, linked);
		worker.prepare(job);
		var result = finished(job, null);
		assertNotNull(result.cuts().getFirst().photo());
		assertEquals(result.cuts().getFirst().photo(), result.cuts().getLast().photo());
		verify(photos, times(1)).realPhotos(anyString(), any());
		verify(images, times(1)).generate(first);
	}

	@Test void neverSendsAnotherRequestAfterLossOfLeaseOrUncertainSubmission() {
		var current = pending(cut("경주", 0));
		when(jobs.checkpointScript(eq(current), any(), eq("IMAGE_SUBMITTING"))).thenReturn(false);
		worker.prepare(current);
		verify(jobs, never()).finish(eq(current), any(), any(), any(), anyInt());
		var recovered = job(current.script(), "IMAGE_SUBMITTING");
		worker.prepare(recovered);
		verify(jobs).finish(recovered, Studio.Status.REVIEW, null, "IMAGE_RESPONSE_UNCERTAIN", 0);
		verify(images, never()).generate(any());
	}

	@Test void requiresConfigurationAndOwnerBudgetBeforeAnyPaidCall() {
		var job = pending(cut("경주", 0));
		when(images.available()).thenReturn(false);
		worker.prepare(job);
		finished(job, "IMAGE_NOT_CONFIGURED");
		verify(jobs, never()).reserveLocalImages(any());
		when(images.available()).thenReturn(true);
		when(jobs.reserveLocalImages(job)).thenReturn(false);
		worker.prepare(job);
		finished(job, "IMAGE_LIMIT_REACHED");
		verify(images, never()).generate(any());
	}

	@Test void noAutomaticSecondSubmissionAfterProviderFailure() {
		var job = pending(cut("월정교", 0), cut("경주", 1));
		when(images.generate(any())).thenThrow(new IllegalStateException());
		worker.prepare(job);
		finished(job, "IMAGE_REQUEST_FAILED");
		verify(images, times(1)).generate(any());
	}

	@Test void localImageConfigurationIsSeparateFromGeneralProviderCredentials() {
		assertFalse(new OpenAiReferenceImageGenerator("general", "https://api.openai.com/v1",
				destinations, true, "disabled").available());
		assertTrue(new OpenAiReferenceImageGenerator("disabled", "http://127.0.0.1:1",
				destinations, true, "fixture").available());
		assertFalse(new OpenAiReferenceImageGenerator("disabled", "https://api.openai.com/v1",
				destinations, false, "fixture").available());
	}

	@Test void verifiesTheLightBeforeSelectingRealPhotosAndReusesGeneratedFramesByDirection() throws Exception {
		var night = new Studio.Cut("다리", "월정교", "야경의 다리와 물결", "Slow pan", null, null, 0, 6, false);
		var day = new Studio.Cut("다리", "월정교", "낮의 다리와 물결", "Slow pan", null, null, 6, 14, true);
		assertFalse(day.continuesMotionFrom(night));
		var dark = new Studio.Photo("https://tong.visitkorea.or.kr/bridge-night.jpg", null, "한국관광공사", "공공누리");
		for (var candidate : List.of(actual, dark)) {
			doReturn(true).when(files).savePhoto(id, candidate);
			var photo = files.photo(id, candidate);
			java.nio.file.Files.createDirectories(photo.getParent());
			var im = new java.awt.image.BufferedImage(320, 480, java.awt.image.BufferedImage.TYPE_INT_RGB);
			var g = im.createGraphics();
			g.setColor(candidate == actual ? java.awt.Color.WHITE : new java.awt.Color(12, 20, 32));
			g.fillRect(0, 0, 320, 480);
			g.dispose();
			javax.imageio.ImageIO.write(im, "jpg", photo.toFile());
		}
		when(photos.realPhotos(eq("월정교"), eq(ShotLight.NIGHT), any())).thenAnswer(call -> Stream.of(actual, dark));
		when(photos.realPhotos(eq("월정교"), eq(ShotLight.DAY), any())).thenAnswer(call -> Stream.of(dark, actual));
		var job = pending(night, day);
		worker.prepare(job);
		var shots = finished(job, null).cuts();
		assertEquals(dark.url(), shots.getFirst().photo().url());
		assertEquals(actual.url(), shots.getLast().photo().url());
		when(photos.candidates("월정교", ShotLight.NIGHT)).thenAnswer(call -> Stream.of(actual, dark));
		when(photos.candidates("월정교", ShotLight.DAY)).thenAnswer(call -> Stream.of(dark, actual));
		assertEquals(shots, references.resolve(id, job.script()).cuts());
		verify(images, never()).generate(any());
		verify(jobs, never()).reserveLocalImages(any());
	}

	@Test void automaticallyGeneratesMissingTimedPhotoOnlyAfterRejectingTheWrongLight() throws Exception {
		var cut = new Studio.Cut("처마", "월정교", "밤의 처마", "Wide view", null, null, 0, 6, false);
		var job = pending(cut);
		var wrong = new Studio.Photo("https://tong.visitkorea.or.kr/daylight.jpg", null, "한국관광공사", "공공누리");
		when(photos.realPhotos(eq(cut.place()), eq(ShotLight.NIGHT), any())).thenAnswer(c -> Stream.of(wrong));
		var path = files.photo(id, wrong);
		java.nio.file.Files.createDirectories(path.getParent());
		java.nio.file.Files.write(path, StudioPhotoLinksTest.sample(320, 480).readAllBytes());
		worker.prepare(job);
		var generated = finished(job, null).cuts().getFirst().photo();
		assertEquals(Studio.PhotoOrigin.AI, generated.origin());
		assertEquals(generated, references.cachedGeneration(id, 0, cut));
		assertNull(references.cachedGeneration(id, 0, new Studio.Cut("처마", "월정교", "노을 속 처마", "Wide view", null, null, 0, 6, false)));
		assertNull(references.cachedGeneration(id, 0, new Studio.Cut("다리", "월정교", "밤의 교각", "Wide view", null, null, 0, 6, false)));
		verify(images, times(1)).generate(cut);
	}

	@Test void honorsCompatibleImageReceiptsFromThePreviousRelease() throws Exception {
		var cut = cut("월정교", 0);
		var key = Studio.digest(("travel-v1\n%s\n0\n%s\n%s".formatted(images.id(), cut.place(),
				com.trendswhat.hypebe.flow.domain.TravelBrief.cues(cut.scene() + " " + cut.motion())))
				.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		var expected = files.saveLocalPhoto(id, StudioPhotoLinksTest.sample(320, 480), Studio.PhotoOrigin.AI, key);
		assertEquals(expected, references.cachedGeneration(id, 0, cut));
		assertEquals(expected, references.generate(id, 0, cut));
		verify(images, never()).generate(any());
	}

	@Test void independentLandmarksCanSearchTogetherButShareOneReservationOnlyAfterLookup() {
		var both = new java.util.concurrent.CountDownLatch(2);
		when(photos.realPhotos(anyString(), any())).thenAnswer(call -> {
			both.countDown();
			if (!both.await(3, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Sequential search");
			return Stream.of(actual);
		});
		doReturn(true).when(files).savePhoto(id, actual);
		doReturn("same").when(files).photoFingerprint(eq(id), eq(actual));
		var job = pending(cut("월정교", 0), cut("첨성대", 1));
		worker.prepare(job);
		var result = finished(job, null);
		assertEquals(1, result.cuts().stream().filter(c -> actual.url().equals(c.photo().url())).count());
		assertEquals(1, result.cuts().stream().filter(c -> c.photo().origin() == Studio.PhotoOrigin.AI).count());
		verify(jobs).reserveLocalImages(job);
		verify(images, times(1)).generate(any());
	}

	private Studio.Script finished(Studio.Job job, String issue) {
		var script = ArgumentCaptor.forClass(Studio.Script.class);
		verify(jobs).finish(eq(job), eq(Studio.Status.REVIEW), script.capture(), eq(issue), eq(0));
		return script.getValue();
	}

	private Studio.Cut cut(String name, int i) {
		return new Studio.Cut(name, name, "전경", "천천히", null, null, i * 10, i * 10 + 10, false);
	}

	private Studio.Job pending(Studio.Cut... cuts) {
		return job(new Studio.Script("경주", null, List.of(cuts)), "PHOTO_LOOKUP");
	}

	private Studio.Job job(Studio.Script script, String phase) {
		var selection = new Studio.Selection("idea-1", "경주", "경주 여행", Studio.AudioMode.SILENT);
		return new Studio.Job(id, "경주 여행", Studio.Status.SCRIPT_PENDING, selection, script, List.of(),
				phase, "fixture", null, null, null, "local", null);
	}
}
