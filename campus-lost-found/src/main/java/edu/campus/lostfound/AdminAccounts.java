package edu.campus.lostfound;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AdminAccounts implements ApplicationRunner {
    record Creation(CampusUser user, boolean alreadyExists) {}
    record Verification(CampusUser user, List<String> recoveryCodes) {
        static Verification failed() { return new Verification(null, List.of()); }
    }

    private final Users users;
    private final AdminRecoveryCodes recoveryCodes;
    private final AdminMfa mfa;
    private final String email;
    private final String initialPassword;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String dummyPassword = passwords.encode("unused-admin-password-check");

    AdminAccounts(Users users, AdminRecoveryCodes recoveryCodes, AdminMfa mfa,
                  @Value("${app.admin.email}") String email,
                  @Value("${app.admin.initial-password}") String initialPassword) {
        this.users = users;
        this.recoveryCodes = recoveryCodes;
        this.mfa = mfa;
        this.email = email.strip().toLowerCase(Locale.ROOT);
        this.initialPassword = initialPassword;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (!mfa.configured()) {
            if (!initialPassword.isBlank()) throw new IllegalStateException("Set ADMIN_MFA_KEY before configuring the admin password.");
            return;
        }
        var existing = users.findByEmail(email);
        if (existing.isPresent()) {
            if (!"ADMIN".equals(existing.get().role)) throw new IllegalStateException("ADMIN_EMAIL already belongs to a student account.");
            return;
        }
        if (initialPassword.isBlank()) return;
        if (initialPassword.length() < 12 || initialPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("ADMIN_INITIAL_PASSWORD must be at least 12 characters and at most 72 UTF-8 bytes.");
        }
        if (email.length() > 180 || !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw new IllegalStateException("Set a valid ADMIN_EMAIL.");
        }
        CampusUser admin = new CampusUser("Mayank", email, passwords.encode(initialPassword));
        admin.role = "ADMIN";
        try {
            users.saveAndFlush(admin);
        } catch (DataIntegrityViolationException collision) {
            if (!users.existsByEmailAndRole(email, "ADMIN")) throw collision;
        }
    }

    boolean configured() {
        return mfa.configured() && users.existsByRoleAndEnabledTrue("ADMIN");
    }

    @Transactional
    public CampusUser checkPassword(String suppliedEmail, String password) {
        if (!mfa.configured() || password.getBytes(StandardCharsets.UTF_8).length > 72) return null;
        CampusUser candidate = users.findByEmail(suppliedEmail.strip().toLowerCase(Locale.ROOT)).orElse(null);
        if (candidate == null || !"ADMIN".equals(candidate.role)) {
            passwords.matches(password, dummyPassword);
            return null;
        }
        CampusUser admin = users.lockById(candidate.id).orElseThrow();
        Instant now = Instant.now();
        if (!admin.enabled || locked(admin, now)) return null;
        if (!passwords.matches(password, admin.passwordHash)) {
            failedAttempt(admin, now);
            return null;
        }
        return admin;
    }

    @Transactional
    public Verification verify(Long userId, String pendingSecret, String code) {
        CampusUser admin = users.lockById(userId).orElse(null);
        Instant now = Instant.now();
        if (admin == null || !admin.enabled || !"ADMIN".equals(admin.role) || locked(admin, now)) {
            return Verification.failed();
        }
        boolean setup = admin.mfaSecret == null;
        if (setup != (pendingSecret != null)) return Verification.failed();
        byte[] secret = mfa.decrypt(setup ? pendingSecret : admin.mfaSecret);
        long step = AdminMfa.matchingStep(secret, code, now, admin.lastTotpStep);
        if (step < 0) {
            if (setup || code.replace("-", "").replace(" ", "").length() != 24) {
                failedAttempt(admin, now);
                return Verification.failed();
            }
            var recovery = recoveryCodes.findByUserIdAndCodeHashAndUsedAtIsNull(admin.id, AdminMfa.recoveryHash(code));
            if (recovery.isEmpty()) {
                failedAttempt(admin, now);
                return Verification.failed();
            }
            recovery.get().usedAt = now;
            recoveryCodes.save(recovery.get());
        } else {
            admin.lastTotpStep = step;
        }
        List<String> issuedCodes = new ArrayList<>();
        if (setup) {
            admin.mfaSecret = pendingSecret;
            for (int number = 0; number < 10; number++) {
                String backup = mfa.newRecoveryCode();
                recoveryCodes.save(new AdminRecoveryCode(admin.id, AdminMfa.recoveryHash(backup)));
                issuedCodes.add(backup);
            }
        }
        admin.authFailures = 0;
        admin.lockedUntil = null;
        users.saveAndFlush(admin);
        return new Verification(admin, issuedCodes);
    }

    private boolean locked(CampusUser admin, Instant now) {
        if (admin.lockedUntil == null) return false;
        if (admin.lockedUntil.isAfter(now)) return true;
        admin.authFailures = 0;
        admin.lockedUntil = null;
        return false;
    }

    @Transactional
    public Creation createAdmin(String currentEmail, String name, String newEmail, String newPassword,
                                String currentPassword, String code) {
        String normalizedEmail = newEmail.strip().toLowerCase(Locale.ROOT);
        CampusUser caller = users.findByEmail(currentEmail).orElse(null);
        if (caller == null) return new Creation(null, false);
        CampusUser admin = users.lockById(caller.id).orElseThrow();
        Instant now = Instant.now();
        if (!admin.enabled || !"ADMIN".equals(admin.role) || admin.mfaSecret == null || locked(admin, now)) {
            return new Creation(null, false);
        }
        if (currentPassword.getBytes(StandardCharsets.UTF_8).length > 72 || !passwords.matches(currentPassword, admin.passwordHash)) {
            failedAttempt(admin, now);
            return new Creation(null, false);
        }
        long step = AdminMfa.matchingStep(mfa.decrypt(admin.mfaSecret), code.strip(), now, admin.lastTotpStep);
        if (step < 0) {
            failedAttempt(admin, now);
            return new Creation(null, false);
        }
        if (users.existsByEmail(normalizedEmail)) return new Creation(null, true);
        if (newPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("The new password must fit within 72 UTF-8 bytes.");
        }
        CampusUser created = new CampusUser(name.strip(), normalizedEmail, passwords.encode(newPassword));
        created.role = "ADMIN";
        users.saveAndFlush(created);
        admin.lastTotpStep = step;
        admin.authFailures = 0;
        admin.lockedUntil = null;
        users.saveAndFlush(admin);
        return new Creation(created, false);
    }

    private void failedAttempt(CampusUser admin, Instant now) {
        admin.authFailures++;
        if (admin.authFailures >= 5) admin.lockedUntil = now.plusSeconds(900);
        users.saveAndFlush(admin);
    }
}
