package edu.campus.lostfound;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Email;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin")
class AdminLogin {
    private static final String PENDING = AdminLogin.class.getName() + ".pending";
    record Pending(Long userId, Instant expiresAt, String setupSecret) {}
    record PasswordInput(@NotBlank @Size(max=180) String email, @NotBlank @Size(max=72) String password) {}
    record CodeInput(@NotBlank @Size(max=40) String code) {}
    record Challenge(boolean setupRequired) {}
    record Setup(String secret, String qrImage) {}
    record SignedIn(Api.UserView user, List<String> recoveryCodes) {}
    record Account(String email, boolean authenticatorEnabled, long recoveryCodesRemaining) {}
    record NewAdmin(@NotBlank @Size(max=80) String name,
                    @NotBlank @Email @Size(max=180) String email,
                    @NotBlank @Size(min=12,max=72) String password,
                    @NotBlank @Size(max=72) String currentPassword,
                    @NotBlank @Size(max=6) String code) {}

    private final AdminAccounts accounts;
    private final AdminMfa mfa;
    private final Users users;
    private final AdminRecoveryCodes recoveryCodes;
    private final SecurityContextRepository contexts;
    private final CsrfTokenRepository csrfTokens;

    AdminLogin(AdminAccounts accounts, AdminMfa mfa, Users users, AdminRecoveryCodes recoveryCodes,
               SecurityContextRepository contexts, CsrfTokenRepository csrfTokens) {
        this.accounts = accounts;
        this.mfa = mfa;
        this.users = users;
        this.recoveryCodes = recoveryCodes;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
    }

    @PostMapping("/auth/start")
    Challenge start(@Valid @RequestBody PasswordInput input, HttpServletRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated() && !(authentication instanceof AnonymousAuthenticationToken)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sign out of your current account before signing in as admin.");
        }
        HttpSession session = request.getSession();
        session.removeAttribute(PENDING);
        CampusUser admin = accounts.checkPassword(input.email(), input.password());
        if (admin == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
            "The sign-in details are incorrect, or access is temporarily locked. Try again later.");
        request.changeSessionId();
        String setupSecret = admin.mfaSecret == null ? mfa.encrypt(mfa.newSecret()) : null;
        session.setAttribute(PENDING, new Pending(admin.id, Instant.now().plusSeconds(300), setupSecret));
        return new Challenge(setupSecret != null);
    }

    @GetMapping("/auth/challenge")
    Challenge challenge(HttpServletRequest request) {
        return new Challenge(pending(request).setupSecret() != null);
    }

    @GetMapping("/auth/setup")
    Setup setup(HttpServletRequest request) {
        Pending pending = pending(request);
        CampusUser admin = users.findById(pending.userId()).orElseThrow(this::expired);
        if (pending.setupSecret() == null || admin.mfaSecret != null || !admin.enabled || !"ADMIN".equals(admin.role)) throw expired();
        byte[] secret = mfa.decrypt(pending.setupSecret());
        return new Setup(AdminMfa.base32(secret), mfa.qrImage(admin.email, secret));
    }

    @PostMapping("/auth/verify")
    SignedIn verify(@Valid @RequestBody CodeInput input, HttpServletRequest request, HttpServletResponse response) {
        Pending pending = pending(request);
        var result = accounts.verify(pending.userId(), pending.setupSecret(), input.code().strip());
        if (result.user() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
            "The code is incorrect, has already been used, or access is temporarily locked. Try a fresh code.");
        request.getSession().removeAttribute(PENDING);
        CampusUser admin = result.user();
        var authentication = UsernamePasswordAuthenticationToken.authenticated(admin.email, null,
            List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        new ChangeSessionIdAuthenticationStrategy().onAuthentication(authentication, request, response);
        new CsrfAuthenticationStrategy(csrfTokens).onAuthentication(authentication, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return new SignedIn(new Api.UserView(admin.id, admin.name, admin.role), result.recoveryCodes());
    }

    @PostMapping("/auth/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(HttpServletRequest request) {
        if (request.getSession(false) != null) request.getSession(false).removeAttribute(PENDING);
    }

    @GetMapping("/account")
    Account account(Principal principal) {
        CampusUser admin = users.findByEmail(principal.getName()).orElseThrow(this::expired);
        if (!admin.enabled || !"ADMIN".equals(admin.role) || admin.mfaSecret == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin access is unavailable.");
        }
        return new Account(admin.email, true, recoveryCodes.countByUserIdAndUsedAtIsNull(admin.id));
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    Api.UserView createAdmin(@Valid @RequestBody NewAdmin input, Principal principal) {
        if (input.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The new password must fit within 72 UTF-8 bytes.");
        }
        var result = accounts.createAdmin(principal.getName(), input.name(), input.email(), input.password(), input.currentPassword(), input.code());
        if (result.alreadyExists()) throw new ResponseStatusException(HttpStatus.CONFLICT, "An account already uses that email address.");
        if (result.user() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
            "Check your password and use a fresh authenticator code. The code used to sign in cannot be reused.");
        return new Api.UserView(result.user().id, result.user().name, result.user().role);
    }

    private Pending pending(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(PENDING) instanceof Pending pending)) throw expired();
        if (pending.expiresAt().isBefore(Instant.now())) {
            session.removeAttribute(PENDING);
            throw expired();
        }
        return pending;
    }

    private ResponseStatusException expired() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Your admin sign-in expired. Enter your password again.");
    }
}
