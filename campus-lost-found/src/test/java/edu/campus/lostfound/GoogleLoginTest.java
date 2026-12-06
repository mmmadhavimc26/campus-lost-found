package edu.campus.lostfound;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:googlelogin;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "app.seed-demo=false", "app.demo-login-enabled=false",
    "GOOGLE_CLIENT_ID=test-client", "GOOGLE_CLIENT_SECRET=test-secret"
})
@AutoConfigureMockMvc
class GoogleLoginTest {
    @Autowired MockMvc mvc;
    @Autowired GoogleStudentService students;
    @Autowired ClientRegistrationRepository registrations;
    @Autowired Users users;
    @Autowired Reports reports;
    @Autowired Claims claims;
    @Autowired PlatformTransactionManager transactionManager;

    @BeforeEach
    void clearRecords() {
        claims.deleteAll();
        reports.deleteAll();
        users.deleteAll();
    }

    private OidcUser identity(String subject, String email, boolean verified, String hostedDomain) {
        var token = OidcIdToken.withTokenValue("signed-test-token")
            .subject(subject).issuer("https://accounts.google.com")
            .audience(List.of("test-client"))
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
            .claim("email", email).claim("email_verified", verified).claim("name", "Mayank");
        if (hostedDomain != null) token.claim("hd", hostedDomain);
        return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_STUDENT")), token.build());
    }

    @Test
    void createsCollegeAccountAndResolvesItsReportsByGoogleSubject() throws Exception {
        OidcUser identity = identity("google-mayank", "mayank@mc.vjti.ac.in", true, "mc.vjti.ac.in");
        CampusUser student = students.signIn(identity);
        assertThat(student.email).isEqualTo("mayank@mc.vjti.ac.in");
        assertThat(student.googleSubject).isEqualTo("google-mayank");
        var login = oidcLogin().clientRegistration(registrations.findByRegistrationId("google")).oidcUser(identity);

        mvc.perform(get("/api/me").with(login))
            .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(student.id))
            .andExpect(jsonPath("$.role").value("STUDENT"))
            .andExpect(jsonPath("$.googleSubject").doesNotExist())
            .andExpect(jsonPath("$.passwordHash").doesNotExist());
        mvc.perform(post("/api/reports").with(login).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"LOST\",\"title\":\"Black wallet\",\"category\":\"BAGS\",\"subtype\":\"WALLET\","
                    + "\"location\":\"LIBRARY\",\"eventDate\":\"" + LocalDate.now() + "\",\"description\":\"Black wallet near the library\"}"))
            .andExpect(status().isCreated());
        mvc.perform(get("/api/me/reports").with(login))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        assertThat(reports.findAll().get(0).ownerId).isEqualTo(student.id);
    }

    @Test
    void repeatedLoginAndUpdatedCollegeEmailKeepTheSameStudentAndReports() {
        CampusUser first = students.signIn(identity("stable-subject", "old@mc.vjti.ac.in", true, "mc.vjti.ac.in"));
        ItemReport report = reports.save(new ItemReport(first.id, new Api.ReportInput(
            "LOST", "Wallet", "BAGS", "WALLET", "LIBRARY", LocalDate.now(), "A black leather wallet")));
        CampusUser again = students.signIn(identity("stable-subject", "new@mc.vjti.ac.in", true, "mc.vjti.ac.in"));
        assertThat(again.id).isEqualTo(first.id);
        assertThat(again.email).isEqualTo("new@mc.vjti.ac.in");
        assertThat(users.count()).isEqualTo(1);
        assertThat(reports.findById(report.id).orElseThrow().ownerId).isEqualTo(first.id);
    }

    @Test
    void rejectsPersonalEmailsLookalikeDomainsAndUnverifiedOrUnmanagedAccounts() {
        var rejected = List.of(
            identity("gmail", "student@gmail.com", true, null),
            identity("lookalike", "student@mc.vjti.ac.in.example.com", true, "mc.vjti.ac.in.example.com"),
            identity("other-college", "student@vjti.ac.in", true, "vjti.ac.in"),
            identity("unverified", "student@mc.vjti.ac.in", false, "mc.vjti.ac.in"),
            identity("unmanaged", "student@mc.vjti.ac.in", true, null),
            identity("wrong-host", "student@mc.vjti.ac.in", true, "example.com")
        );
        for (OidcUser identity : rejected) {
            assertThatThrownBy(() -> students.signIn(identity)).isInstanceOf(OAuth2AuthenticationException.class);
        }
        assertThat(users.count()).isZero();
    }

    @Test
    void emailCollisionCannotTakeOverExistingAccounts() {
        CampusUser existing = users.saveAndFlush(new CampusUser("Existing student", "student@mc.vjti.ac.in", "UNUSED"));
        assertThatThrownBy(() -> students.signIn(identity("new-google-subject", existing.email, true, "mc.vjti.ac.in")))
            .isInstanceOf(OAuth2AuthenticationException.class);
        assertThat(users.findById(existing.id).orElseThrow().googleSubject).isNull();
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void concurrentFirstSignInsCreateOneAccount() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        try {
            var identity = identity("shared-subject", "student@mc.vjti.ac.in", true, "mc.vjti.ac.in");
            var first = executor.submit(() -> students.signIn(identity));
            var second = executor.submit(() -> students.signIn(identity));
            assertThat(first.get().id).isEqualTo(second.get().id);
            assertThat(users.count()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void reusesTheSameGoogleAccountCommittedBetweenTheSubjectAndEmailLookups() {
        CampusUser committed = new CampusUser("Mayank", "student@mc.vjti.ac.in", "GOOGLE_SIGN_IN_ONLY");
        committed.id = 500L;
        committed.googleSubject = "same-subject";
        Users concurrentUsers = mock(Users.class);
        when(concurrentUsers.findByGoogleSubject("same-subject")).thenReturn(Optional.empty());
        when(concurrentUsers.findByEmail(committed.email)).thenReturn(Optional.of(committed));
        when(concurrentUsers.saveAndFlush(committed)).thenReturn(committed);
        var service = new GoogleStudentService(concurrentUsers, transactionManager);
        assertThat(service.signIn(identity("same-subject", committed.email, true, "mc.vjti.ac.in")).id)
            .isEqualTo(committed.id);
    }

    @Test
    void disabledStudentsCannotSignInOrUseAnExistingSession() throws Exception {
        var identity = identity("disabled", "disabled@mc.vjti.ac.in", true, "mc.vjti.ac.in");
        CampusUser student = students.signIn(identity);
        student.enabled = false;
        users.saveAndFlush(student);
        assertThatThrownBy(() -> students.signIn(identity)).isInstanceOf(OAuth2AuthenticationException.class);
        mvc.perform(get("/api/me").with(oidcLogin()
                .clientRegistration(registrations.findByRegistrationId("google")).oidcUser(identity)))
            .andExpect(status().isForbidden());
    }

    @Test
    void productionSignInOptionsDisableDemoAccessAndDoNotExposeCredentials() throws Exception {
        mvc.perform(get("/api/auth/options"))
            .andExpect(status().isOk()).andExpect(content().json("{\"googleEnabled\":true,\"demoEnabled\":false}"));
        mvc.perform(get("/api/auth/demo-accounts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/demo-accounts").with(user("student@mc.vjti.ac.in")))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/demo").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"mayank\"}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void startsGoogleSignInWithThePublicHttpsCallbackBehindRenderProxy() throws Exception {
        var result = mvc.perform(get("/oauth2/authorization/google")
                .header("X-Forwarded-Proto", "https").header("X-Forwarded-Host", "campus-lost-found-7pw0.onrender.com")
                .header("X-Forwarded-Port", "443"))
            .andExpect(status().is3xxRedirection()).andReturn();
        assertThat(result.getResponse().getRedirectedUrl())
            .startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
            .contains("client_id=test-client")
            .contains("redirect_uri=https://campus-lost-found-7pw0.onrender.com/login/oauth2/code/google")
            .contains("state=").contains("nonce=")
            .doesNotContain("test-secret");
    }

    @Test
    void callbackRejectsMissingOrWrongState() throws Exception {
        mvc.perform(get("/login/oauth2/code/google").param("code", "fake-code").param("state", "fake-state"))
            .andExpect(redirectedUrl("/?signin=failed"));
        var start = mvc.perform(get("/oauth2/authorization/google")).andReturn();
        var session = (MockHttpSession) start.getRequest().getSession(false);
        mvc.perform(get("/login/oauth2/code/google").session(session)
                .param("code", "fake-code").param("state", "wrong-state"))
            .andExpect(redirectedUrl("/?signin=failed"));
        mvc.perform(get("/api/me").session(session)).andExpect(status().isUnauthorized());
        assertThat(users.count()).isZero();
    }
}
