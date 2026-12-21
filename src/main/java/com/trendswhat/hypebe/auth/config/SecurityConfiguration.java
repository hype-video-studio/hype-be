package com.trendswhat.hypebe.auth.config;

import com.trendswhat.hypebe.auth.repository.Users;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

	private static final String GUEST_LOGIN = "/api/auth/guest";

	@Bean
	UserDetailsService guestAccounts(Users users) {
		return number -> {
			var guest = users.guest(number).orElseThrow(() -> new UsernameNotFoundException("Unknown guest"));
			return User.withUsername("guest:" + guest.number()).password(guest.passwordHash()).roles("GUEST").build();
		};
	}

	@Bean
	BCryptPasswordEncoder guestPasswordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	SecurityFilterChain security(HttpSecurity http, Users users,
			@Value("${app.cors.allowed-origin}") String frontend) throws Exception {
		var guestLogin = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, GUEST_LOGIN);
		var google = new OidcUserService();
		return http
				.cors(Customizer.withDefaults())
				.authorizeHttpRequests(auth -> auth
						.requestMatchers(guestLogin).permitAll()
						.requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
						.requestMatchers(HttpMethod.GET, "/release.json", "/api/studio/references/{flow}/{key}/{expires}/{file}").permitAll()
						.requestMatchers(HttpMethod.HEAD, "/release.json", "/api/studio/references/{flow}/{key}/{expires}/{file}").permitAll()
						.anyRequest().authenticated())
				.exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
				.requestCache(AbstractHttpConfigurer::disable)
				// Flow creation accepts only JSON, with credentialed CORS restricted to the frontend.
				// The frontend submits a plain cross-origin form here, so it cannot carry a CSRF token.
				// A forged request can at most sign the user out, and SameSite=Lax already blocks
				// cross-site POSTs from sending the session cookie.
				.csrf(csrf -> csrf
						.ignoringRequestMatchers(request -> guestLogin.matches(request) && frontend.equals(request.getHeader("Origin")))
						.ignoringRequestMatchers("/api/auth/logout", "/api/flows/*/ideas", "/api/flows",
								"/api/flows/{id}/studio/script", "/api/flows/{id}/studio/video", "/api/flows/{id}/studio/audio",
								"/api/flows/{id}/studio/video/recover", "/api/flows/{id}/studio/audio/silent")
						.ignoringRequestMatchers(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
								"/api/flows/{id}/studio/photos/retry"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
										"/api/flows/{id}/studio/video/versions"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
										"/api/flows/{id}/studio/audio-edit/media"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
										"/api/flows/{id}/studio/audio-edit/exports"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
										"/api/flows/{id}/studio/timeline/media"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
										"/api/flows/{id}/studio/timeline/previews"))
						.ignoringRequestMatchers(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT,
								"/api/flows/{id}/studio/photos/{index}/choices/{choiceId}"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT, "/api/flows/{id}/name"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT, "/api/flows/{id}/restore"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT, "/api/flows/{id}/prompt"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/flows/{id}/copies"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/flows/trash/move"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/flows/trash/empty"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/flows/local-project"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT,
										"/api/flows/{id}/studio/photos/{index}/upload"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT,
										"/api/flows/{id}/studio/video/versions/{version}/publish"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT,
										"/api/flows/{id}/studio/audio-edit"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT,
										"/api/flows/{id}/studio/timeline"),
								PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT,
										"/api/flows/{id}/studio/script/order"))
						.ignoringRequestMatchers(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.DELETE, "/api/flows/{id}")))
				.logout(logout -> logout
						.logoutUrl("/api/auth/logout")
						.deleteCookies("HYPE_SESSION")
						.logoutSuccessUrl(frontend + "/"))
				.formLogin(login -> login
						.loginPage(GUEST_LOGIN)
						.loginProcessingUrl(GUEST_LOGIN)
						.successHandler((request, response, auth) -> response.setStatus(204))
						.failureHandler((request, response, error) -> response.setStatus(401)))
				.oauth2Login(login -> login
						.userInfoEndpoint(info -> info.oidcUserService(request -> {
							var user = google.loadUser(request);
							if (user.getEmail() == null || !Boolean.TRUE.equals(user.getEmailVerified())) {
								throw new OAuth2AuthenticationException(new OAuth2Error("unverified_email"));
							}
							users.recordLogin(user.getSubject(), user.getEmail());
							return user;
						}))
						.defaultSuccessUrl(frontend + "/", true)
						.failureUrl(frontend + "/#login-failed"))
				.build();
	}
}
