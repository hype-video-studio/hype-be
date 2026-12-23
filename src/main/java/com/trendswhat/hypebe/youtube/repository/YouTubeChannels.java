package com.trendswhat.hypebe.youtube.repository;

import java.util.concurrent.ConcurrentHashMap;

import com.trendswhat.hypebe.youtube.domain.YouTubeChannel;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Session;
import org.springframework.stereotype.Repository;

// Keep access tokens out of the JDBC session. Reconnect after token expiry or a process restart.
@Repository
public class YouTubeChannels {
	private final ConcurrentHashMap<Session, YouTubeChannel> channels = new ConcurrentHashMap<>();

	public void connect(Session session, YouTubeChannel channel) {
		channels.values().removeIf(YouTubeChannel::expired);
		channels.put(session, channel);
	}

	public YouTubeChannel find(Session session) {
		return channels.computeIfPresent(session, (key, channel) -> channel.expired() ? null : channel);
	}

	public void forget(Session session, YouTubeChannel channel) {
		channels.remove(session, channel);
	}
}
