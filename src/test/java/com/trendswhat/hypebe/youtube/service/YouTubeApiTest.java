package com.trendswhat.hypebe.youtube.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Approval;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class YouTubeApiTest {
	@Test
	void exchangesCodeThenUploadsApprovedPrivateMetadataAndVideo(@TempDir Path dir) throws IOException {
		var registration = ClientRegistration.withRegistrationId("google").clientId("client").clientSecret("secret")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
				.tokenUri("https://oauth2.googleapis.com/token")
				.redirectUri("http://localhost:8080/login/oauth2/code/google").build();
		var builder = RestClient.builder();
		var server = MockRestServiceServer.bindTo(builder).build();
		var api = new YouTubeApi(registration, builder.build());
		var request = api.authorize("challenge").getQuery();
		assertTrue(request.contains("redirect_uri=http://localhost:8080/api/youtube/callback"));
		assertTrue(request.contains("state=challenge"));
		assertFalse(request.contains("secret"));
		server.expect(requestTo("https://oauth2.googleapis.com/token")).andExpect(method(HttpMethod.POST))
				.andRespond(withSuccess("""
						{"access_token":"access","expires_in":3600,
						"scope":"https://www.googleapis.com/auth/youtube.upload https://www.googleapis.com/auth/youtube.readonly"}
						""", MediaType.APPLICATION_JSON));
		server.expect(requestTo("https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true"))
				.andExpect(header("Authorization", "Bearer access"))
				.andRespond(withSuccess("{\"items\":[{\"snippet\":{\"title\":\"channel\"}}]}", MediaType.APPLICATION_JSON));
		String location = "https://www.googleapis.com/upload/youtube/v3/videos?upload_id=abcdef";
		server.expect(requestTo("https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status"))
				.andExpect(header("Authorization", "Bearer access"))
				.andExpect(header("X-Upload-Content-Length", "3"))
				.andExpect(content().json("""
						{"snippet":{"title":"Title","description":"#Shorts"},
						 "status":{"privacyStatus":"private","selfDeclaredMadeForKids":false,"containsSyntheticMedia":true}}
						""")).andRespond(withSuccess().header("Location", location));
		var bytes = new byte[]{1, 2, 3};
		server.expect(requestTo(location)).andExpect(method(HttpMethod.PUT)).andExpect(header("Content-Length", "3")).andExpect(content().bytes(bytes))
				.andExpect(content().contentType("video/mp4")).andExpect(header("Authorization", "Bearer access"))
				.andRespond(withSuccess("{\"id\":\"video123\"}", MediaType.APPLICATION_JSON));

		var channel = api.exchange("code");
		assertEquals("channel", channel.title());
		var approval = new Approval(UUID.randomUUID(), true, "Title", "#Shorts", "private", false, true);
		var result = new YouTubeUploader(builder.build(), tools.jackson.databind.json.JsonMapper.builder().build()).upload(channel, approval, Files.write(dir.resolve("clip.mp4"), bytes));
		assertEquals("https://www.youtube.com/shorts/video123", result.url());
		server.verify();
	}
}
