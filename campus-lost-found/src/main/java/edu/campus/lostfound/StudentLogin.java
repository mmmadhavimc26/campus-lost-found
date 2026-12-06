package edu.campus.lostfound;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class StudentLogin {
    record LoginOptions(boolean googleEnabled, boolean demoEnabled) {}

    private final ObjectProvider<ClientRegistrationRepository> registrations;
    private final boolean demoEnabled;

    StudentLogin(ObjectProvider<ClientRegistrationRepository> registrations,
                 @Value("${app.demo-login-enabled}") boolean demoEnabled) {
        this.registrations = registrations;
        this.demoEnabled = demoEnabled;
    }

    @GetMapping("/api/auth/options")
    LoginOptions options() {
        return new LoginOptions(registrations.getIfAvailable() != null, demoEnabled);
    }
}
