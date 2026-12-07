package edu.campus.lostfound;

import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderNotFoundException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;

@Configuration
class SecurityConfig {
    @Bean SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean CsrfTokenRepository csrfTokenRepository() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean AuthenticationManager authenticationManager() {
        return authentication -> { throw new ProviderNotFoundException("Password sign-in is not available."); };
    }

    @Bean SecurityFilterChain security(HttpSecurity http, SecurityContextRepository contexts,
                                      CsrfTokenRepository csrfTokens, GoogleStudentService googleStudents,
                                      ObjectProvider<ClientRegistrationRepository> registrations,
                                      @Value("${app.demo-login-enabled}") boolean demoEnabled) throws Exception {
        http.authorizeHttpRequests(access -> access
            .requestMatchers("/", "/index.html", "/styles.css", "/app.js", "/admin.html", "/admin.js", "/admin-review.js", "/favicon.svg", "/error",
                "/api/health", "/api/csrf", "/api/auth/options", "/oauth2/authorization/google", "/login/oauth2/code/google").permitAll()
            .requestMatchers("/api/admin/auth/**").permitAll()
            .requestMatchers("/api/admin/**").hasRole("ADMIN")
            .requestMatchers("/api/auth/demo", "/api/auth/demo-accounts").access((authentication, context) ->
                new AuthorizationDecision(demoEnabled))
            .requestMatchers("/api/auth/register", "/api/auth/login").denyAll()
            .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/reports", "/api/options").permitAll()
            .anyRequest().authenticated())
            .securityContext(context -> context.securityContextRepository(contexts))
            .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens))
            .formLogin(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .logout(logout -> logout.logoutUrl("/api/auth/logout")
                .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)))
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, exception) -> {
                    response.setStatus(401);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"code\":\"SIGN_IN_REQUIRED\",\"message\":\"Your session has ended. Sign in again to continue.\"}");
                })
                .accessDeniedHandler((request, response, exception) -> {
                    response.setStatus(403);
                    response.setContentType("application/json");
                    if (exception instanceof CsrfException) {
                        response.getWriter().write("{\"code\":\"CSRF_INVALID\",\"message\":\"The form session has expired. Please try again.\"}");
                    } else {
                        response.getWriter().write("{\"code\":\"ACCESS_DENIED\",\"message\":\"You do not have permission to perform this action.\"}");
                    }
                }))
            .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; base-uri 'self'; frame-ancestors 'none'; form-action 'self'")));
        if (registrations.getIfAvailable() != null) {
            http.oauth2Login(login -> login
                .loginPage("/?signin=required")
                .userInfoEndpoint(info -> info.oidcUserService(googleStudents))
                .defaultSuccessUrl("/?signin=success", true)
                .failureHandler((request, response, exception) -> {
                    String code = "failed";
                    if (exception instanceof OAuth2AuthenticationException failure
                            && Set.of("college_only", "account_disabled", "account_conflict")
                                .contains(failure.getError().getErrorCode())) {
                        code = failure.getError().getErrorCode();
                    }
                    response.sendRedirect("/?signin=" + code);
                }));
        }
        return http.build();
    }
}
