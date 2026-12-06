package edu.campus.lostfound;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:adminlogin;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "app.seed-demo=false", "app.demo-login-enabled=false",
    "app.admin.email=admin@example.test", "app.admin.initial-password=test-admin-password-42",
    "app.admin.mfa-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
class AdminLoginTest {
    private static final String EMAIL = "admin@example.test";
    private static final String PASSWORD = "test-admin-password-42";
    private static final String PENDING = AdminLogin.class.getName() + ".pending";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AdminAccounts admins;
    @Autowired AdminMfa mfa;
    @Autowired Users users;
    @Autowired Reports reports;
    @Autowired Claims claims;
    @Autowired AdminRecoveryCodes recoveryCodes;

    @BeforeEach
    void resetAdmin() {
        recoveryCodes.deleteAll();
        claims.deleteAll();
        reports.deleteAll();
        users.deleteAll();
        admins.run(new DefaultApplicationArguments());
    }

    private MockHttpSession start() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/admin/auth/start").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD))))
            .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private byte[] setupSecret(MockHttpSession session) {
        return mfa.decrypt(((AdminLogin.Pending) session.getAttribute(PENDING)).setupSecret());
    }

    private MvcResult verify(MockHttpSession session, String code) throws Exception {
        return mvc.perform(post("/api/admin/auth/verify").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("code", code))))
            .andReturn();
    }

    private JsonNode enrol() throws Exception {
        MockHttpSession session = start();
        var result = verify(session, AdminMfa.code(setupSecret(session), Instant.now().getEpochSecond() / 30));
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void passwordAloneCannotAccessAdminApisOrBecomeAuthenticated() throws Exception {
        MockHttpSession session = start();
        mvc.perform(get("/api/me").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/account").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/auth/setup").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.secret").isString())
            .andExpect(jsonPath("$.qrImage").value(org.hamcrest.Matchers.startsWith("data:image/png;base64,")));
        assertThat(users.findByEmail(EMAIL).orElseThrow().mfaSecret).isNull();
    }

    @Test
    void browsingReportsAndReturningToAdminKeepsTheAuthenticatedSession() throws Exception {
        MockHttpSession session = start();
        assertThat(verify(session, AdminMfa.code(setupSecret(session), Instant.now().getEpochSecond() / 30))
            .getResponse().getStatus()).isEqualTo(200);
        String sessionId = session.getId();
        for (String path : List.of("/", "/app.js", "/api/csrf", "/api/options", "/api/auth/options", "/api/me/reports", "/api/reports", "/admin.html", "/api/admin/account")) {
            mvc.perform(get(path).session(session)).andExpect(status().isOk());
        }
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.role").value("ADMIN"));
        assertThat(session.getId()).isEqualTo(sessionId);
    }

    private String freshAdminCode() {
        CampusUser admin = users.findByEmail(EMAIL).orElseThrow();
        return AdminMfa.code(mfa.decrypt(admin.mfaSecret), admin.lastTotpStep + 1);
    }

    private Map<String, String> newAdmin(String email, String code) {
        return Map.of("name", "Security Staff", "email", email, "password", "another-admin-password-42",
            "currentPassword", PASSWORD, "code", code);
    }

    @Test
    void existingAdminCanCreateAnotherWhoSignsInAndEnrolsTheirOwnAuthenticator() throws Exception {
        MockHttpSession session = start();
        byte[] firstSecret = setupSecret(session);
        assertThat(verify(session, AdminMfa.code(firstSecret, Instant.now().getEpochSecond() / 30))
            .getResponse().getStatus()).isEqualTo(200);
        mvc.perform(post("/api/admin/accounts").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(newAdmin("second@example.test", freshAdminCode()))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.role").value("ADMIN"))
            .andExpect(jsonPath("$.passwordHash").doesNotExist());
        CampusUser second = users.findByEmail("second@example.test").orElseThrow();
        assertThat(second.role).isEqualTo("ADMIN");
        assertThat(second.mfaSecret).isNull();
        var result = mvc.perform(post("/api/admin/auth/start").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", second.email, "password", "another-admin-password-42"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.setupRequired").value(true)).andReturn();
        var secondSession = (MockHttpSession) result.getRequest().getSession(false);
        byte[] secondSecret = setupSecret(secondSession);
        assertThat(secondSecret).isNotEqualTo(firstSecret);
        assertThat(verify(secondSession, AdminMfa.code(secondSecret, Instant.now().getEpochSecond() / 30))
            .getResponse().getStatus()).isEqualTo(200);
        mvc.perform(get("/api/admin/account").session(secondSession))
            .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(second.email))
            .andExpect(jsonPath("$.recoveryCodesRemaining").value(10));
    }

    @Test
    void accountCreationRequiresAdminAccessAndFreshPasswordAndAuthenticatorProof() throws Exception {
        var input = newAdmin("second@example.test", "123456");
        mvc.perform(post("/api/admin/accounts").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(input)))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/accounts").with(user("student@mc.vjti.ac.in").roles("STUDENT")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(input)))
            .andExpect(status().isForbidden());
        MockHttpSession session = start();
        String used = AdminMfa.code(setupSecret(session), Instant.now().getEpochSecond() / 30);
        assertThat(verify(session, used).getResponse().getStatus()).isEqualTo(200);
        mvc.perform(post("/api/admin/accounts").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(newAdmin("second@example.test", used))))
            .andExpect(status().isUnauthorized());
        var wrongPassword = new java.util.HashMap<>(newAdmin("second@example.test", freshAdminCode()));
        wrongPassword.put("currentPassword", "wrong-password");
        mvc.perform(post("/api/admin/accounts").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(wrongPassword)))
            .andExpect(status().isUnauthorized());
        assertThat(users.findByEmail("second@example.test")).isEmpty();
    }

    @Test
    void creationCannotPromoteOrOverwriteExistingStudentAccounts() throws Exception {
        MockHttpSession session = start();
        assertThat(verify(session, AdminMfa.code(setupSecret(session), Instant.now().getEpochSecond() / 30))
            .getResponse().getStatus()).isEqualTo(200);
        CampusUser student = users.saveAndFlush(new CampusUser("Student", "student@mc.vjti.ac.in", "UNUSED"));
        mvc.perform(post("/api/admin/accounts").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(newAdmin(student.email, freshAdminCode()))))
            .andExpect(status().isConflict());
        assertThat(users.findById(student.id).orElseThrow().role).isEqualTo("STUDENT");
    }

    @Test
    void setupCreatesAdminSessionAndTenHashedBackupCodesAndLogoutWorks() throws Exception {
        MockHttpSession session = start();
        String oldId = session.getId();
        var result = verify(session, AdminMfa.code(setupSecret(session), Instant.now().getEpochSecond() / 30));
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        assertThat(body.path("user").path("role").asText()).isEqualTo("ADMIN");
        assertThat(body.path("recoveryCodes").size()).isEqualTo(10);
        assertThat(session.getId()).isNotEqualTo(oldId);
        assertThat(session.getAttribute(PENDING)).isNull();
        CampusUser admin = users.findByEmail(EMAIL).orElseThrow();
        assertThat(admin.passwordHash).startsWith("$2a$").isNotEqualTo(PASSWORD);
        assertThat(admin.mfaSecret).isNotNull();
        assertThat(recoveryCodes.findAll()).allSatisfy(code -> {
            assertThat(code.codeHash).hasSize(64);
            assertThat(code.codeHash).doesNotContain("-");
        });
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/api/admin/account").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.recoveryCodesRemaining").value(10))
            .andExpect(jsonPath("$.mfaSecret").doesNotExist());
        mvc.perform(get("/api/admin/auth/setup").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/logout").session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/admin/account")).andExpect(status().isUnauthorized());
    }

    @Test
    void verificationRequiresPasswordProofAndCsrfAndRejectsRoleInjection() throws Exception {
        mvc.perform(get("/api/admin/auth/setup")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/auth/verify").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"123456\"}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/auth/start").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD))))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post("/api/admin/auth/start").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD, "role", "ADMIN"))))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/account").with(user("student@mc.vjti.ac.in").roles("STUDENT")))
            .andExpect(status().isForbidden());
    }

    @Test
    void wrongPasswordsAndCodesPersistFailuresAndLockFurtherAttempts() throws Exception {
        MockHttpSession session = start();
        byte[] secret = setupSecret(session);
        for (int count = 0; count < 5; count++) {
            assertThat(verify(session, "invalid-code").getResponse().getStatus()).isEqualTo(401);
        }
        CampusUser admin = users.findByEmail(EMAIL).orElseThrow();
        assertThat(admin.authFailures).isEqualTo(5);
        assertThat(admin.lockedUntil).isAfter(Instant.now());
        assertThat(verify(session, AdminMfa.code(secret, Instant.now().getEpochSecond() / 30))
            .getResponse().getStatus()).isEqualTo(401);
        admin.lockedUntil = Instant.now().minusSeconds(1);
        users.saveAndFlush(admin);
        MockHttpSession unlocked = start();
        assertThat(verify(unlocked, AdminMfa.code(setupSecret(unlocked), Instant.now().getEpochSecond() / 30))
            .getResponse().getStatus()).isEqualTo(200);
        assertThat(users.findByEmail(EMAIL).orElseThrow().authFailures).isZero();
    }

    @Test
    void wrongPasswordIsRecordedAndCannotCreateAChallenge() throws Exception {
        mvc.perform(post("/api/admin/auth/start").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", EMAIL, "password", "wrong-password"))))
            .andExpect(status().isUnauthorized());
        assertThat(users.findByEmail(EMAIL).orElseThrow().authFailures).isEqualTo(1);
        mvc.perform(get("/api/admin/auth/challenge")).andExpect(status().isUnauthorized());
    }

    @Test
    void authenticatorCodesAndBackupCodesCannotBeReused() throws Exception {
        JsonNode enrolment = enrol();
        CampusUser admin = users.findByEmail(EMAIL).orElseThrow();
        MockHttpSession replay = start();
        String usedCode = AdminMfa.code(mfa.decrypt(admin.mfaSecret), admin.lastTotpStep);
        assertThat(verify(replay, usedCode).getResponse().getStatus()).isEqualTo(401);
        String backup = enrolment.path("recoveryCodes").get(0).asText();
        assertThat(verify(replay, backup).getResponse().getStatus()).isEqualTo(200);
        assertThat(verify(start(), backup).getResponse().getStatus()).isEqualTo(401);
        assertThat(recoveryCodes.countByUserIdAndUsedAtIsNull(admin.id)).isEqualTo(9);
    }

    @Test
    void concurrentBackupCodeUseSucceedsOnlyOnce() throws Exception {
        String backup = enrol().path("recoveryCodes").get(0).asText();
        MockHttpSession first = start();
        MockHttpSession second = start();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> verify(first, backup).getResponse().getStatus());
            var two = executor.submit(() -> verify(second, backup).getResponse().getStatus());
            assertThat(List.of(one.get(), two.get())).containsExactlyInAnyOrder(200, 401);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void expiredPasswordChallengeCannotEnrolAnAuthenticator() throws Exception {
        MockHttpSession session = start();
        var pending = (AdminLogin.Pending) session.getAttribute(PENDING);
        byte[] secret = mfa.decrypt(pending.setupSecret());
        session.setAttribute(PENDING, new AdminLogin.Pending(pending.userId(), Instant.now().minusSeconds(1), pending.setupSecret()));
        assertThat(verify(session, AdminMfa.code(secret, Instant.now().getEpochSecond() / 30))
            .getResponse().getStatus()).isEqualTo(401);
        assertThat(users.findByEmail(EMAIL).orElseThrow().mfaSecret).isNull();
    }

    @Test
    void restartsKeepPasswordAndAuthenticatorAndNeverPromoteExistingStudents() throws Exception {
        enrol();
        CampusUser original = users.findByEmail(EMAIL).orElseThrow();
        var restarted = new AdminAccounts(users, recoveryCodes, mfa, EMAIL, "different-new-password");
        restarted.run(new DefaultApplicationArguments());
        CampusUser afterRestart = users.findByEmail(EMAIL).orElseThrow();
        assertThat(afterRestart.passwordHash).isEqualTo(original.passwordHash);
        assertThat(afterRestart.mfaSecret).isEqualTo(original.mfaSecret);
        assertThat(afterRestart.id).isEqualTo(original.id);
        users.saveAndFlush(new CampusUser("Student", "student@mc.vjti.ac.in", "UNUSED"));
        var collision = new AdminAccounts(users, recoveryCodes, mfa, "student@mc.vjti.ac.in", PASSWORD);
        assertThatThrownBy(() -> collision.run(new DefaultApplicationArguments())).isInstanceOf(IllegalStateException.class);
        assertThat(users.findByEmail("student@mc.vjti.ac.in").orElseThrow().role).isEqualTo("STUDENT");
    }
}
