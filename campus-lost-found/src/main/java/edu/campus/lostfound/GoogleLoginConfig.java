package edu.campus.lostfound;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.env.Environment;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.util.StringUtils;

@Configuration
@Conditional(GoogleLoginConfig.CredentialsConfigured.class)
class GoogleLoginConfig {
    @Bean
    ClientRegistrationRepository clientRegistrations(Environment environment) {
        var google = CommonOAuth2Provider.GOOGLE.getBuilder("google")
            .clientId(environment.getRequiredProperty("GOOGLE_CLIENT_ID"))
            .clientSecret(environment.getRequiredProperty("GOOGLE_CLIENT_SECRET"))
            .scope("openid", "email", "profile")
            .redirectUri("{baseUrl}/login/oauth2/code/google")
            .build();
        return new InMemoryClientRegistrationRepository(google);
    }

    static class CredentialsConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var environment = context.getEnvironment();
            return StringUtils.hasText(environment.getProperty("GOOGLE_CLIENT_ID"))
                && StringUtils.hasText(environment.getProperty("GOOGLE_CLIENT_SECRET"));
        }
    }
}
