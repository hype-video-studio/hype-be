package com.trendswhat.hypebe.studio.service;

import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class AgnesVideoProgressTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void reportsTheProviderProgressWithoutTrustingInternalFields() {
        var result = AgnesVideoGenerator.parseResult(json.readTree("""
                {"status":"processing","progress":38,"internal_progress":0}
                """));
        assertNull(result.locator());
        assertEquals(38, result.progress());
        assertNull(AgnesVideoGenerator.parseResult(json.readTree("""
                {"status":"pending","internal_progress":88}
                """)).progress());
    }

    @Test
    void clampsPendingProgressBelowCompletionAndNeverRegresses() {
        var asset = Studio.Asset.waiting(AgnesVideoGenerator.ID, null)
                .withStatus(Studio.AssetStatus.SUBMITTED, "video_a", null);
        assertEquals(42, asset.withProgress(42).withProgress(2).progress());
        assertEquals(99, asset.withProgress(100).deferred().progress());
        assertNull(asset.withProgress(101).progress());
        assertEquals(Studio.AssetStatus.SUBMITTED, asset.withProgress(100).status());
    }
}
