package com.trendswhat.hypebe.config;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
class CorsConfiguration {

	@Bean
	UrlBasedCorsConfigurationSource corsConfigurationSource(@Value("${app.cors.allowed-origin}") String allowedOrigin) {
		var api = new org.springframework.web.cors.CorsConfiguration();
		api.setAllowedOrigins(List.of(allowedOrigin));
		api.setAllowCredentials(true);
		api.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE"));
		api.setAllowedHeaders(List.of("Accept", "Authorization", "Content-Type"));
		var source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/api/**", api);
		return source;
	}
}
