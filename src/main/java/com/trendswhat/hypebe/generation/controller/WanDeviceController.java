package com.trendswhat.hypebe.generation.controller;

import com.trendswhat.hypebe.generation.domain.WanDevice;
import com.trendswhat.hypebe.generation.service.WanVideoModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Optional device information in the authenticated local workspace, even before a project exists. */
@RestController
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class WanDeviceController {
	private final WanVideoModel model;

	WanDeviceController(WanVideoModel model) { this.model = model; }

	@GetMapping("/api/studio/device/wan")
	ResponseEntity<WanDevice.Machine> inspect() {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(model.inspect());
	}
}
