package com.trendswhat.hypebe.config;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.filter.CorsFilter;

@Configuration(proxyBeanMethods = false)
class ApiCorsConfiguration {

	@Bean
	FilterRegistrationBean<CorsFilter> apiCorsFilter(
			@Value("${app.cors.allowed-origin}") String allowedOrigin, SecurityFilterProperties security) {
		var cors = new CorsConfiguration().applyPermitDefaultValues();
		cors.setAllowedOrigins(List.of(allowedOrigin));
		cors.setAllowCredentials(true);
		cors.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE"));
		cors.setAllowedHeaders(List.of("Accept", "Authorization", "Content-Type", "X-Hype-Import", "X-CSRF-TOKEN"));

		var registration = new FilterRegistrationBean<>(new CorsFilter(request -> cors));
		registration.addUrlPatterns("/api/*");
		registration.setOrder(security.getOrder() - 1);
		return registration;
	}
}
