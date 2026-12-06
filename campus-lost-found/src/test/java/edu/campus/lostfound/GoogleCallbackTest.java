package edu.campus.lostfound;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.Arrays;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:googlecallback;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "app.seed-demo=false", "app.demo-login-enabled=false"
})
@AutoConfigureMockMvc
@Import(GoogleCallbackTest.ProviderConfig.class)
class GoogleCallbackTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, FakeIdentity> IDENTITIES = new ConcurrentHashMap<>();
    private static final RSAKey KEY;
    private static final HttpServer PROVIDER;

    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            PROVIDER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            PROVIDER.createContext("/jwks", exchange -> respond(exchange, 200, new JWKSet(KEY.toPublicJWK()).toString()));
            PROVIDER.createContext("/token", exchange -> {
                var fields = parameters(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String code = fields.get("code");
                FakeIdentity identity = code == null ? null : IDENTITIES.get(code);
                if (identity == null) {
                    respond(exchange, 400, "{\"error\":\"invalid_grant\"}");
                    return;
                }
                respond(exchange, 200, JSON.writeValueAsString(Map.of(
                    "access_token", code, "token_type", "Bearer", "expires_in", 300,
                    "scope", "openid email profile", "id_token", identity.jwt())));
            });
            PROVIDER.createContext("/userinfo", exchange -> {
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                FakeIdentity identity = authorization == null ? null : IDENTITIES.get(authorization.replace("Bearer ", ""));
                respond(exchange, identity == null ? 401 : 200,
                    identity == null ? "{}" : JSON.writeValueAsString(identity.profile()));
            });
            PROVIDER.start();
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    record FakeIdentity(String jwt, Map<String, Object> profile) {}

    @TestConfiguration
    static class ProviderConfig {
        @Bean @Primary
        ClientRegistrationRepository testProvider() {
            String base = "http://127.0.0.1:" + PROVIDER.getAddress().getPort();
            return new InMemoryClientRegistrationRepository(CommonOAuth2Provider.GOOGLE.getBuilder("google")
                .clientId("test-client").clientSecret("test-secret")
                .tokenUri(base + "/token").jwkSetUri(base + "/jwks").userInfoUri(base + "/userinfo").build());
        }
    }

    @Autowired MockMvc mvc;
    @Autowired Users users;
    @Autowired Reports reports;
    @Autowired Claims claims;

    @BeforeEach
    void clearRecords() {
        claims.deleteAll();
        reports.deleteAll();
        users.deleteAll();
        IDENTITIES.clear();
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop(0);
    }

    @Test
    void completesSignedTokenCallbackCreatesSessionAndSignsOut() throws Exception {
        var result = callback("mayank@mc.vjti.ac.in", "mc.vjti.ac.in", false);
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/?signin=success");
        var session = (MockHttpSession) result.getRequest().getSession(false);
        mvc.perform(get("/api/me").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Mayank"))
            .andExpect(jsonPath("$.role").value("STUDENT"));
        assertThat(users.count()).isEqualTo(1);
        mvc.perform(post("/api/auth/logout").session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void validGoogleTokenFromPersonalAccountCannotCreateStudentSession() throws Exception {
        var result = callback("mayank@gmail.com", "gmail.com", false);
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/?signin=college_only");
        var session = (MockHttpSession) result.getRequest().getSession(false);
        mvc.perform(get("/api/me").session(session)).andExpect(status().isUnauthorized());
        assertThat(users.count()).isZero();
    }

    @Test
    void signedTokenWithWrongNonceCannotSignIn() throws Exception {
        var result = callback("mayank@mc.vjti.ac.in", "mc.vjti.ac.in", true);
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/?signin=failed");
        assertThat(users.count()).isZero();
    }

    private org.springframework.test.web.servlet.MvcResult callback(String email, String hostedDomain, boolean wrongNonce) throws Exception {
        var start = mvc.perform(get("/oauth2/authorization/google")).andReturn();
        var session = (MockHttpSession) start.getRequest().getSession(false);
        var request = parameters(URI.create(start.getResponse().getRedirectedUrl()).getRawQuery());
        Map<String, Object> profile = Map.of("sub", "student-subject", "email", email,
            "email_verified", true, "hd", hostedDomain, "name", "Mayank");
        var claims = new JWTClaimsSet.Builder().issuer("https://accounts.google.com")
            .audience("test-client").subject("student-subject")
            .issueTime(Date.from(Instant.now())).expirationTime(Date.from(Instant.now().plusSeconds(300)))
            .claim("nonce", wrongNonce ? "wrong-nonce" : request.get("nonce"));
        profile.forEach(claims::claim);
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(KEY));
        String code = UUID.randomUUID().toString();
        IDENTITIES.put(code, new FakeIdentity(jwt.serialize(), profile));
        return mvc.perform(get("/login/oauth2/code/google").session(session)
                .param("code", code).param("state", request.get("state")))
            .andExpect(status().is3xxRedirection()).andReturn();
    }

    private static Map<String, String> parameters(String query) {
        return Arrays.stream(query.split("&")).map(field -> field.split("=", 2))
            .collect(Collectors.toMap(field -> URLDecoder.decode(field[0], StandardCharsets.UTF_8),
                field -> field.length == 2 ? URLDecoder.decode(field[1], StandardCharsets.UTF_8) : ""));
    }

    private static void respond(HttpExchange exchange, int status, String json) throws java.io.IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
