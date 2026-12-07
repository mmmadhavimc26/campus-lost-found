package edu.campus.lostfound;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin")
class AdminReview {
    record Decision(@NotBlank @Pattern(regexp="APPROVE|REJECT") String decision,
                    @NotBlank @Size(min=5,max=1000) String reason, @NotNull @Min(0) Long version) {
        Decision { reason = reason == null ? null : reason.strip(); }
    }
    record Custody(@NotBlank @Size(max=120) String location, @NotBlank @Size(min=5,max=500) String note,
                   @NotNull @Min(0) Long version) {
        Custody { location = location == null ? null : location.strip(); note = note == null ? null : note.strip(); }
    }
    record HandoverInput(@NotNull Long claimId, @NotNull @Min(0) Long version,
                         @AssertTrue boolean confirmed, @NotBlank @Size(min=5,max=500) String note) {
        HandoverInput { note = note == null ? null : note.strip(); }
    }
    record ReportReview(Api.ReportView report, String ownerName, String ownerEmail, String reason,
                        Instant reviewedAt, long version, Long approvedClaimId, String custodyLocation) {}
    record ClaimReview(Long id, Long reportId, String reportTitle, String reportStatus, Long claimantId,
                       String claimantName, String claimantEmail, String privateDetails, String status,
                       String reason, Instant reviewedAt, long version, Long lostReportId) {}
    record EventView(Long id, String action, String reason, String location, String staffName, Instant createdAt) {}
    record Receipt(Long id, Long reportId, Long claimId, Long lostReportId, String recipientName,
                   String staffName, Instant confirmedAt, String note) {}
    record Details(ReportReview report, List<ClaimReview> claims, List<EventView> history, Receipt handover) {}

    private final Users users;
    private final Reports reports;
    private final Claims claims;
    private final ItemEvents events;
    private final Handovers handovers;

    AdminReview(Users users, Reports reports, Claims claims, ItemEvents events, Handovers handovers) {
        this.users = users; this.reports = reports; this.claims = claims; this.events = events; this.handovers = handovers;
    }

    private CampusUser admin(Principal principal) {
        CampusUser user = users.findByEmail(principal.getName()).orElseThrow(() -> error(HttpStatus.UNAUTHORIZED, "Sign in again."));
        if (!user.enabled || !"ADMIN".equals(user.role)) throw error(HttpStatus.FORBIDDEN, "Admin access is unavailable.");
        return user;
    }

    private CampusUser user(Long id) { return users.findById(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Account not found.")); }
    private ItemReport report(Long id) { return reports.findById(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Report not found.")); }
    private ItemReport lockedReport(Long id) { return reports.lockById(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Report not found.")); }
    private ItemClaim claim(Long id) { return claims.findById(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Claim not found.")); }

    private ReportReview reportView(ItemReport report) {
        CampusUser owner = user(report.ownerId);
        return new ReportReview(Api.view(report), owner.name, owner.email, report.reviewReason, report.reviewedAt,
            report.version, report.approvedClaimId, report.custodyLocation);
    }

    private ClaimReview claimView(ItemClaim claim) {
        CampusUser claimant = user(claim.claimantId);
        ItemReport found = report(claim.reportId);
        return new ClaimReview(claim.id, found.id, found.title, found.status, claimant.id, claimant.name, claimant.email,
            claim.privateDetails, claim.status, claim.reviewReason, claim.reviewedAt, claim.version, claim.lostReportId);
    }

    private Receipt receipt(ItemHandover handover) {
        ItemClaim claim = claim(handover.claimId);
        return new Receipt(handover.id, handover.reportId, claim.id, handover.lostReportId,
            user(claim.claimantId).name, user(handover.handedOverBy).name, handover.confirmedAt, handover.note);
    }

    private void version(long current, long supplied) {
        if (current != supplied) throw error(HttpStatus.CONFLICT, "This record has changed. Refresh and review it again.");
    }

    private void event(ItemReport report, ItemClaim claim, CampusUser admin, String action, String reason) {
        events.save(new ItemEvent(report.id, claim == null ? null : claim.id, admin.id, action, reason, report.custodyLocation));
    }

    private void decide(ItemClaim claim, String status, String reason, CampusUser admin) {
        claim.status = status; claim.reviewReason = reason; claim.reviewedBy = admin.id; claim.reviewedAt = Instant.now();
        claims.saveAndFlush(claim);
    }

    @GetMapping("/reports")
    @Transactional(readOnly=true)
    List<ReportReview> reportQueue(@RequestParam(defaultValue="REVIEW") String filter, Principal principal) {
        admin(principal);
        if (!Set.of("REVIEW", "OPEN", "REJECTED", "RECOVERED", "CANCELLED", "ALL").contains(filter))
            throw error(HttpStatus.BAD_REQUEST, "Choose a listed report filter.");
        return reports.findForAdmin(filter, PageRequest.of(0, 200, Sort.by(Sort.Direction.DESC, "createdAt", "id")))
            .stream().map(this::reportView).toList();
    }

    @GetMapping("/claims")
    @Transactional(readOnly=true)
    List<ClaimReview> claimQueue(@RequestParam(defaultValue="PENDING") String filter, Principal principal) {
        admin(principal);
        if (!Set.of("PENDING", "APPROVED", "REJECTED", "HANDED_OVER", "ALL").contains(filter))
            throw error(HttpStatus.BAD_REQUEST, "Choose a listed claim filter.");
        return claims.findForAdmin(filter, PageRequest.of(0, 200, Sort.by(Sort.Direction.DESC, "createdAt", "id")))
            .stream().map(this::claimView).toList();
    }

    @GetMapping("/reports/{id}")
    @Transactional(readOnly=true)
    Details details(@PathVariable Long id, Principal principal) {
        admin(principal);
        List<EventView> history = events.findByReportIdOrderByCreatedAtAscIdAsc(id).stream()
            .map(event -> new EventView(event.id, event.action, event.reason, event.location, user(event.actorId).name, event.createdAt)).toList();
        return new Details(reportView(report(id)), claims.findByReportIdOrderByCreatedAtAsc(id).stream().map(this::claimView).toList(),
            history, handovers.findByReportId(id).map(this::receipt).orElse(null));
    }

    @PostMapping("/reports/{id}/decision")
    @Transactional
    ReportReview decideReport(@PathVariable Long id, @Valid @RequestBody Decision input, Principal principal) {
        CampusUser admin = admin(principal);
        ItemReport report = lockedReport(id);
        version(report.version, input.version());
        if (!"OPEN".equals(report.status)) throw error(HttpStatus.CONFLICT, "Only open reports can be reviewed.");
        boolean reject = "REJECT".equals(input.decision());
        if (reject && (report.approvedClaimId != null || claims.existsByLostReportIdAndStatusIn(id, List.of("PENDING", "APPROVED"))))
            throw error(HttpStatus.CONFLICT, "Review the active ownership claims before rejecting this report.");
        report.reviewStatus = reject ? "REJECTED" : "APPROVED";
        report.reviewReason = input.reason(); report.reviewedBy = admin.id; report.reviewedAt = Instant.now();
        if (reject) {
            report.status = "REJECTED";
            for (ItemClaim claim : claims.findByReportIdOrderByCreatedAtAsc(id)) {
                if ("PENDING".equals(claim.status)) {
                    String reason = "The found-item report was rejected. " + input.reason();
                    if (reason.length() > 1000) reason = reason.substring(0, 1000);
                    decide(claim, "REJECTED", reason, admin);
                    event(report, claim, admin, "CLAIM_REJECTED", reason);
                }
            }
        }
        reports.saveAndFlush(report);
        event(report, null, admin, reject ? "REPORT_REJECTED" : "REPORT_APPROVED", input.reason());
        return reportView(report);
    }

    @PostMapping("/claims/{id}/decision")
    @Transactional
    ClaimReview decideClaim(@PathVariable Long id, @Valid @RequestBody Decision input, Principal principal) {
        CampusUser admin = admin(principal);
        Long reportId = claims.reportIdForClaim(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Claim not found."));
        ItemReport report = lockedReport(reportId);
        ItemClaim claim = claim(id);
        version(claim.version, input.version());
        boolean approve = "APPROVE".equals(input.decision());
        if (!Set.of("PENDING", "APPROVED").contains(claim.status) || (approve && !"PENDING".equals(claim.status)))
            throw error(HttpStatus.CONFLICT, "This claim has already been decided. Refresh to see its status.");
        if (approve) {
            if (!"OPEN".equals(report.status)) throw error(HttpStatus.CONFLICT, "This report is no longer open.");
            if (report.approvedClaimId != null && !report.approvedClaimId.equals(id))
                throw error(HttpStatus.CONFLICT, "Another claim is approved for this item. Resolve that claim first.");
            if (claim.lostReportId != null) {
                ItemReport lost = lockedReport(claim.lostReportId);
                if (!"OPEN".equals(lost.status)) throw error(HttpStatus.CONFLICT, "The linked lost report is no longer open.");
                if (claims.existsByLostReportIdAndStatus(lost.id, "APPROVED"))
                    throw error(HttpStatus.CONFLICT, "Another approved claim is already linked to this lost report.");
            }
            report.approvedClaimId = id;
        } else if (Objects.equals(report.approvedClaimId, id)) {
            report.approvedClaimId = null;
        }
        decide(claim, approve ? "APPROVED" : "REJECTED", input.reason(), admin);
        reports.saveAndFlush(report);
        event(report, claim, admin, approve ? "CLAIM_APPROVED" : "CLAIM_REJECTED", input.reason());
        return claimView(claim);
    }

    @PostMapping("/reports/{id}/custody")
    @Transactional
    ReportReview custody(@PathVariable Long id, @Valid @RequestBody Custody input, Principal principal) {
        CampusUser admin = admin(principal);
        ItemReport report = lockedReport(id);
        version(report.version, input.version());
        if (!"FOUND".equals(report.kind) || !"OPEN".equals(report.status))
            throw error(HttpStatus.CONFLICT, "Only open found items can have custody updates.");
        String action = report.custodyLocation == null ? "ITEM_RECEIVED" : "ITEM_MOVED";
        report.custodyLocation = input.location();
        reports.saveAndFlush(report);
        event(report, null, admin, action, input.note());
        return reportView(report);
    }

    @PostMapping("/reports/{id}/handover")
    @Transactional
    Receipt handover(@PathVariable Long id, @Valid @RequestBody HandoverInput input, Principal principal) {
        CampusUser admin = admin(principal);
        ItemReport report = lockedReport(id);
        var previous = handovers.findByReportId(id);
        if (previous.isPresent()) {
            if (!previous.get().claimId.equals(input.claimId())) throw error(HttpStatus.CONFLICT, "This item has already been handed over.");
            return receipt(previous.get());
        }
        ItemClaim claim = claim(input.claimId());
        version(claim.version, input.version());
        if (!claim.reportId.equals(id) || !"FOUND".equals(report.kind) || !"OPEN".equals(report.status)
                || !"APPROVED".equals(claim.status) || !Objects.equals(report.approvedClaimId, claim.id))
            throw error(HttpStatus.CONFLICT, "Only the approved claimant can receive this open found item.");
        Instant now = Instant.now();
        if (claim.lostReportId != null) {
            ItemReport lost = lockedReport(claim.lostReportId);
            if (!"OPEN".equals(lost.status) || !"LOST".equals(lost.kind) || !lost.ownerId.equals(claim.claimantId))
                throw error(HttpStatus.CONFLICT, "The linked lost report is no longer eligible for recovery.");
            lost.status = "RECOVERED"; lost.closedAt = now;
            reports.saveAndFlush(lost);
        }
        report.status = "RECOVERED"; report.closedAt = now;
        reports.saveAndFlush(report);
        claim.status = "HANDED_OVER";
        claims.saveAndFlush(claim);
        ItemHandover handover = new ItemHandover();
        handover.reportId = id; handover.claimId = claim.id; handover.lostReportId = claim.lostReportId;
        handover.handedOverBy = admin.id; handover.confirmedAt = now; handover.note = input.note();
        handovers.saveAndFlush(handover);
        for (ItemClaim other : claims.findByReportIdOrderByCreatedAtAsc(id)) {
            if ("PENDING".equals(other.status)) {
                String reason = "The item was handed over after another ownership claim was verified.";
                decide(other, "REJECTED", reason, admin);
                event(report, other, admin, "CLAIM_REJECTED", reason);
            }
        }
        event(report, claim, admin, "ITEM_HANDED_OVER", input.note());
        return receipt(handover);
    }

    private ResponseStatusException error(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
}
