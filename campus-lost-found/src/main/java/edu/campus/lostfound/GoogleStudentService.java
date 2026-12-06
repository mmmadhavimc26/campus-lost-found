package edu.campus.lostfound;

import java.util.List;
import java.util.Locale;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class GoogleStudentService extends OidcUserService {
    private static final String COLLEGE_DOMAIN = "mc.vjti.ac.in";

    private final Users users;
    private final TransactionTemplate transactions;

    GoogleStudentService(Users users, PlatformTransactionManager transactionManager) {
        this.users = users;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Override
    public OidcUser loadUser(OidcUserRequest request) {
        OidcUser identity = super.loadUser(request);
        signIn(identity);
        return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_STUDENT")),
            identity.getIdToken(), identity.getUserInfo());
    }

    CampusUser signIn(OidcUser identity) {
        var token = identity.getIdToken();
        String email = token.getEmail();
        String subject = token.getSubject();
        String hostedDomain = token.getClaimAsString("hd");
        if (!Boolean.TRUE.equals(token.getEmailVerified()) || email == null || email.length() > 180
                || subject == null || subject.isBlank() || subject.length() > 255) {
            throw rejected("invalid_identity");
        }
        email = email.strip().toLowerCase(Locale.ROOT);
        String emailDomain = email.substring(email.lastIndexOf('@') + 1);
        if (!COLLEGE_DOMAIN.equals(emailDomain) || !COLLEGE_DOMAIN.equalsIgnoreCase(hostedDomain)) {
            throw rejected("college_only");
        }
        String verifiedEmail = email;
        try {
            return transactions.execute(status -> saveStudent(identity, subject, verifiedEmail));
        } catch (DataIntegrityViolationException collision) {
            try {
                return transactions.execute(status -> saveStudent(identity, subject, verifiedEmail));
            } catch (DataIntegrityViolationException repeatedCollision) {
                throw rejected("account_conflict");
            }
        }
    }

    private CampusUser saveStudent(OidcUser identity, String subject, String email) {
        CampusUser student = users.findByGoogleSubject(subject).orElse(null);
        CampusUser emailOwner = users.findByEmail(email).orElse(null);
        if (student == null && emailOwner != null && subject.equals(emailOwner.googleSubject)) {
            student = emailOwner;
        }
        if (emailOwner != null && (student == null || !emailOwner.id.equals(student.id))) {
            throw rejected("account_conflict");
        }
        String name = identity.getIdToken().getFullName();
        if (name == null || name.isBlank()) name = email.substring(0, email.indexOf('@'));
        name = name.strip();
        if (name.length() > 80) name = name.substring(0, 80);
        if (student == null) {
            student = new CampusUser(name, email, "GOOGLE_SIGN_IN_ONLY");
            student.googleSubject = subject;
        }
        if (!student.enabled) throw rejected("account_disabled");
        student.name = name;
        student.email = email;
        return users.saveAndFlush(student);
    }

    private OAuth2AuthenticationException rejected(String code) {
        return new OAuth2AuthenticationException(new OAuth2Error(code));
    }
}
