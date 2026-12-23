package com.trendswhat.hypebe.editor.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StudioExportBundleTest {
	@Test void namesFilesConsistentlyAndOmitsUnusedTracks(@TempDir Path work) throws Exception {
		var mp4 = Files.write(work.resolve("example.mp4"), new byte[]{0, 1, 2, 3, 4});
		var vtt = Files.writeString(work.resolve("example.vtt"),"WEBVTT\n자막");
		for (boolean extras : List.of(false, true)) {
			var bytes = new ByteArrayOutputStream();
			StudioExportBundle.write(bytes, "ab45cdef".repeat(8), mp4, extras ? vtt : null, extras ? "자료 출처" : "");
			var entries = new LinkedHashMap<String,byte[]>();
			try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
				for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
					entries.put(entry.getName(), zip.readAllBytes());
			}
			assertArrayEquals(Files.readAllBytes(mp4), entries.get("Hype-ab45cdef.mp4"));
			assertEquals(extras ? 4 : 2, entries.size());
			assertTrue(new String(entries.get("편집본.txt"), StandardCharsets.UTF_8).contains("ab45cdef"));
			if (extras) {
				assertArrayEquals(Files.readAllBytes(vtt), entries.get("Hype-ab45cdef.vtt"));
				assertEquals("자료 출처", new String(entries.get("출처.txt"), StandardCharsets.UTF_8));
			}
		}
	}
}
