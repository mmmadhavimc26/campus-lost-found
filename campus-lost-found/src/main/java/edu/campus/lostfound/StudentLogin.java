package edu.campus.lostfound;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class StudentLogin {
    record LoginOptions(boolean googleEnabled, boolean demoEnabled, boolean adminEnabled) {}

    private final ObjectProvider<ClientRegistrationRepository> registrations;
    private final boolean demoEnabled;
    private final AdminAccounts admins;

    StudentLogin(ObjectProvider<ClientRegistrationRepository> registrations,
                 @Value("${app.demo-login-enabled}") boolean demoEnabled, AdminAccounts admins) {
        this.registrations = registrations;
        this.demoEnabled = demoEnabled;
        this.admins = admins;
    }

    @GetMapping("/api/auth/options")
    LoginOptions options() {
        return new LoginOptions(registrations.getIfAvailable() != null, demoEnabled, admins.configured());
    }
}
