package com.trendswhat.hypebe.studio.service;

import java.awt.Color;
import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class TravelVideoTitlesTest {
	@TempDir Path work;

	@Test
	void putsEachLandmarkOnItsCutAndGroupsPhotoCreditsAtTheEnd() throws Exception {
		var firstPhoto = new Studio.Photo("https://example.com/temple.jpg", "https://example.com/temple", "한국관광공사", "공공누리 제1유형");
		var secondPhoto = new Studio.Photo("https://example.com/park.jpg", "https://example.com/park", "한국관광공사", "공공누리 제1유형");
		var script = new Studio.Script("서울 여행", null, List.of(
				new Studio.Cut("첫 장면", "문묘", "", "", null, firstPhoto, 0, 15, false, "Munmyo Shrine"),
				new Studio.Cut("마지막 장면", "효창공원", "", "", null, secondPhoto, 15, 30, false, "Hyochang Park")),
				new Studio.Destination("서울", "Seoul"));

		var image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
		var graphics = image.createGraphics();
		graphics.setColor(Color.WHITE);
		graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
		graphics.dispose();
		var bright = work.resolve("bright.png");
		ImageIO.write(image, "PNG", bright.toFile());
		var layout = TravelVideoTitles.prepare(work, new Font(Font.SERIF, Font.PLAIN, 24), script,
				photo -> photo.equals(secondPhoto) ? bright : null);

		assertThat(Files.readString(work.resolve("title-1.txt"))).isEqualTo("Munmyo Shrine");
		assertThat(Files.readString(work.resolve("title-5.txt"))).isEqualTo("SEOUL");
		assertThat(Files.readString(work.resolve("title-7.txt"))).isEqualTo("한국관광공사 / 공공누리 제1유형");
		assertThat(work.resolve("title-8.txt")).doesNotExist();
		assertThat(layout.filters()).contains("x='w-tw-64':y='115+0':fontcolor=0x171611:borderw=1:bordercolor=0xfaf7ed@0.45:enable='gte(n,360)*lt(n,720)'",
				"enable='lt(n,36)+gte(t,27)'", "boxcolor=black@0.68:boxborderw=3:enable='gte(t,27)'");
		assertThat(layout.metadata()).contains("https://example.com/temple", "https://example.com/park");
	}

	@Test
	void aReorderedPlaceUsesItsNewFramesAndCreditsStillUseTheFinalThreeSeconds() throws Exception {
		var photo = new Studio.Photo("https://example.com/photo.jpg", "https://example.com", "Credit", "CC BY");
		var script = new Studio.Script("서울 여행", null, List.of(
				new Studio.Cut("첫 컷", "문묘", "", "", null, photo, 0, 15, false),
				new Studio.Cut("둘째 컷", "효창공원", "", "", null, null, 15, 30, false)));
		var spans = List.of(new StudioTimeline.SourceSpan(1, 0, 360), new StudioTimeline.SourceSpan(0, 360, 720));
		var layout = TravelVideoTitles.prepare(work, new Font(Font.SERIF, Font.PLAIN, 24), script, spans, reference -> null);

		assertThat(Files.readString(work.resolve("title-0.txt"))).isEqualTo("효창공원");
		assertThat(Files.readString(work.resolve("title-1.txt"))).isEqualTo("문묘");
		assertThat(layout.filters()).containsPattern("textfile=title-0\\.txt:[^,]+enable='gte\\(n,0\\)\\*lt\\(n,360\\)'");
		assertThat(layout.filters()).contains("enable='lt(n,36)+gte(t,27)'", "boxborderw=3:enable='gte(t,27)'");
	}

	@Test
	void usesTheScriptTitleForAnExistingStoryboardWithoutBilingualLabels() throws Exception {
		var script = new Studio.Script("기존 프로젝트", null,
				List.of(new Studio.Cut("장면", "문묘", "", "", null, null, 0, 30, false)));
		var layout = TravelVideoTitles.prepare(work, new Font(Font.SERIF, Font.PLAIN, 24), script, photo -> null);

		assertThat(Files.readString(work.resolve("title-0.txt"))).isEqualTo("문묘");
		assertThat(Files.readString(work.resolve("title-1.txt"))).isEqualTo("기존 프로젝트");
		assertThat(layout.filters()).doesNotContain("boxcolor");
		assertThat(layout.metadata()).isEmpty();
	}

	@Test
	void wrapsAKoreanTitleBetweenWords() throws Exception {
		var title = "서울, 마당에서 마당으로";
		var script = new Studio.Script(title, null,
				List.of(new Studio.Cut("장면", "문묘", "", "", null, null, 0, 30, false)));
		// Korean fallback fonts vary by OS. Fit two words in the 588px title area.
		var base = new Font(Font.MONOSPACED, Font.PLAIN, 60);
		var width = base.getStringBounds("서울, 마당에서", new FontRenderContext(null, true, true)).getWidth();
		var font = base.deriveFont(AffineTransform.getScaleInstance(520 / width, 1));

		TravelVideoTitles.prepare(work, font, script, photo -> null);

		assertThat(Files.readString(work.resolve("title-1.txt"))).isEqualTo("서울, 마당에서");
		assertThat(Files.readString(work.resolve("title-2.txt"))).isEqualTo("마당으로");
	}
}
