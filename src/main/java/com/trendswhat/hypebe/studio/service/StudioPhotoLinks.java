package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class StudioPhotoLinks {
	private static final long VALID_SECONDS = Duration.ofHours(4).toSeconds();
	private final StudioFiles files;
	private final URI origin;
	private final Clock clock;

	@Autowired
	StudioPhotoLinks(StudioFiles files, @Value("${studio.references.public-origin:}") String origin) {
		this(files, origin, Clock.systemUTC());
	}

	StudioPhotoLinks(StudioFiles files, String publicOrigin, Clock clock) {
		this.files = files;
		this.clock = clock;
		this.origin = publicOrigin.isBlank() ? null : URI.create(publicOrigin);
		if (origin != null && (!"https".equals(origin.getScheme()) || origin.getHost() == null
				|| origin.getUserInfo() != null || !origin.getRawPath().isEmpty()
				|| origin.getRawQuery() != null || origin.getFragment() != null)) {
			throw new IllegalArgumentException("Studio reference origin must be a public HTTPS origin");
		}
	}

	boolean available() { return origin != null; }

	String url(UUID flow, Studio.Photo photo) {
		if (!available()) throw new MediaGenerator.Rejected();
		var key = StudioFiles.photoKey(photo);
		long expires = clock.instant().getEpochSecond() + VALID_SECONDS;
		try {
			var signature = Base64.getUrlEncoder().withoutPadding().encodeToString(sign(flow, key, expires, signingKey()));
			return origin + "/api/studio/references/" + flow + "/" + key + "/" + expires + "/" + signature + ".jpg";
		} catch (IOException ex) {
			throw new MediaGenerator.Rejected();
		}
	}

	public Path resolve(UUID flow, String key, long expires, String signature) throws IOException {
		long now = clock.instant().getEpochSecond();
		var signingKey = files.referenceSigningKey();
		if (!available() || expires <= now || expires > now + VALID_SECONDS || !key.matches("[0-9a-f]{64}")
				|| !signature.matches("[A-Za-z0-9_-]{43}") || !Files.isRegularFile(signingKey)) return null;
		if (!MessageDigest.isEqual(sign(flow, key, expires, Files.readAllBytes(signingKey)),
				Base64.getUrlDecoder().decode(signature))) return null;
		return files.referenceFile(flow, key);
	}

	private byte[] signingKey() throws IOException {
		var target = files.referenceSigningKey();
		if (!Files.isRegularFile(target)) {
			Files.createDirectories(target.getParent());
			var temporary = Files.createTempFile(target.getParent(), "reference-key-", ".tmp");
			try {
				var seed = new byte[32];
				new SecureRandom().nextBytes(seed);
				Files.write(temporary, seed);
				try {
					Files.createLink(target, temporary);
				} catch (FileAlreadyExistsException concurrent) {
					// Another worker created the shared signing key.
				}
			} finally {
				Files.deleteIfExists(temporary);
			}
		}
		return Files.readAllBytes(target);
	}

	private static byte[] sign(UUID flow, String key, long expires, byte[] secret) {
		try {
			var mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret, "HmacSHA256"));
			return mac.doFinal((flow + "\n" + key + "\n" + expires).getBytes(StandardCharsets.UTF_8));
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("Could not sign a reference link", ex);
		}
	}
}
