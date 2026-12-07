package edu.campus.lostfound;

import jakarta.persistence.*;
import java.time.*;

@Entity @Table(name="app_users")
class CampusUser {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(nullable=false) String name;
    @Column(nullable=false, unique=true) String email;
    @Column(name="google_subject", unique=true, length=255) String googleSubject;
    @Column(name="password_hash", nullable=false) String passwordHash;
    @Column(nullable=false, length=20) String role = "STUDENT";
    @Column(name="mfa_secret", length=255) String mfaSecret;
    @Column(name="last_totp_step", nullable=false) long lastTotpStep = -1;
    @Column(name="auth_failures", nullable=false) int authFailures;
    @Column(name="locked_until") Instant lockedUntil;
    boolean enabled = true;
    protected CampusUser() {}
    CampusUser(String name, String email, String hash) { this.name=name; this.email=email; this.passwordHash=hash; }
}

@Entity @Table(name="admin_recovery_codes")
class AdminRecoveryCode {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="user_id", nullable=false) Long userId;
    @Column(name="code_hash", nullable=false, unique=true, length=64) String codeHash;
    @Column(name="used_at") Instant usedAt;
    protected AdminRecoveryCode() {}
    AdminRecoveryCode(Long userId, String codeHash) { this.userId = userId; this.codeHash = codeHash; }
}

@Entity @Table(name="reports")
class ItemReport {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="owner_id", nullable=false) Long ownerId;
    String kind;
    String title;
    String category;
    @Column(nullable=false) String subtype;
    String location;
    @Column(name="event_date") LocalDate eventDate;
    @Column(length=700) String description;
    @Column(name="created_at") Instant createdAt = Instant.now();
    String status = "OPEN";
    @Column(name="review_status", nullable=false, length=20) String reviewStatus = "PENDING";
    @Column(name="review_reason", length=1000) String reviewReason;
    @Column(name="reviewed_by") Long reviewedBy;
    @Column(name="reviewed_at") Instant reviewedAt;
    @Column(name="approved_claim_id") Long approvedClaimId;
    @Column(name="custody_location", length=120) String custodyLocation;
    @Column(name="closed_at") Instant closedAt;
    @Version @Column(nullable=false) long version;
    protected ItemReport() {}
    ItemReport(Long owner, Api.ReportInput input) {
        ownerId=owner; kind=input.kind(); title=input.title().strip(); category=input.category();
        subtype = input.subtype() != null && !input.subtype().isBlank() ? input.subtype().strip() : MatchingService.defaultSubtype(input.category());
        location=input.location(); eventDate=input.eventDate(); description=input.description().strip();
    }
}

@Entity @Table(name="claims", uniqueConstraints=@UniqueConstraint(columnNames={"report_id","claimant_id"}))
class ItemClaim {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="report_id") Long reportId;
    @Column(name="claimant_id") Long claimantId;
    @Column(name="lost_report_id") Long lostReportId;
    @Column(name="private_details", length=1500) String privateDetails;
    @Column(name="created_at") Instant createdAt = Instant.now();
    String status = "PENDING";
    @Column(name="review_reason", length=1000) String reviewReason;
    @Column(name="reviewed_by") Long reviewedBy;
    @Column(name="reviewed_at") Instant reviewedAt;
    @Version @Column(nullable=false) long version;
    protected ItemClaim() {}
    ItemClaim(Long report, Long user, String details) { reportId=report; claimantId=user; privateDetails=details.strip(); }
}

@Entity @Table(name="item_events")
class ItemEvent {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="report_id", nullable=false) Long reportId;
    @Column(name="claim_id") Long claimId;
    @Column(name="actor_id", nullable=false) Long actorId;
    @Column(nullable=false, length=40) String action;
    @Column(nullable=false, length=1500) String reason;
    @Column(length=120) String location;
    @Column(name="created_at", nullable=false) Instant createdAt = Instant.now();
    protected ItemEvent() {}
    ItemEvent(Long reportId, Long claimId, Long actorId, String action, String reason, String location) {
        this.reportId = reportId; this.claimId = claimId; this.actorId = actorId;
        this.action = action; this.reason = reason; this.location = location;
    }
}

@Entity @Table(name="item_handovers")
class ItemHandover {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="report_id", nullable=false, unique=true) Long reportId;
    @Column(name="claim_id", nullable=false, unique=true) Long claimId;
    @Column(name="lost_report_id", unique=true) Long lostReportId;
    @Column(name="handed_over_by", nullable=false) Long handedOverBy;
    @Column(name="confirmed_at", nullable=false) Instant confirmedAt = Instant.now();
    @Column(nullable=false, length=500) String note;
    protected ItemHandover() {}
}
