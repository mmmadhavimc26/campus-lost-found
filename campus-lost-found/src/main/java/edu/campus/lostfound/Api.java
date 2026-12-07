package edu.campus.lostfound;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.*;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController @RequestMapping("/api")
class Api {
    private final Users users; private final Reports reports; private final Claims claims; private final Handovers handovers;
    Api(Users users, Reports reports, Claims claims, Handovers handovers) { this.users=users; this.reports=reports; this.claims=claims; this.handovers=handovers; }
    record ReportInput(@NotBlank @Pattern(regexp="LOST|FOUND") String kind,
                       @NotBlank @Size(min=3,max=100) String title, @NotBlank String category,
                       String subtype,
                       @NotBlank String location, @NotNull @PastOrPresent LocalDate eventDate,
                       @NotBlank @Size(min=10,max=700) String description) {
        public ReportInput(String kind, String title, String category, String location, LocalDate eventDate, String description) {
            this(kind, title, category, null, location, eventDate, description);
        }
    }
    record ReportEditInput(@NotBlank @Size(min=3,max=100) String title, @NotBlank String category,
                           String subtype,
                           @NotBlank String location, @NotNull @PastOrPresent LocalDate eventDate,
                           @NotBlank @Size(min=10,max=700) String description) {}
    record ClaimInput(@NotBlank @Size(min=15,max=1500) String privateDetails, Long lostReportId) {
        ClaimInput(String privateDetails) { this(privateDetails, null); }
    }
    record UserView(Long id, String name, String role) {}
    record ReportView(Long id, String kind, String title, String category, String subtype, String location, LocalDate eventDate, String description, String status, String reviewStatus) {}
    record OwnerReportView(Long id, String kind, String title, String category, String subtype, String location, LocalDate eventDate,
                           String description, String status, String reviewStatus, String decisionReason, Instant reviewedAt) {}
    record MatchView(ReportView report, int score, String classification, String reason) {}
    record ClaimView(Long id, ReportView report, String status, String privateDetails, Instant createdAt,
                     String decisionReason, Instant reviewedAt, Long lostReportId, String collectionLocation, Instant handedOverAt) {}
    static ReportView view(ItemReport r) { return new ReportView(r.id,r.kind,r.title,r.category,r.subtype,r.location,r.eventDate,r.description,r.status,r.reviewStatus); }
    static OwnerReportView ownedView(ItemReport r) {
        return new OwnerReportView(r.id,r.kind,r.title,r.category,r.subtype,r.location,r.eventDate,r.description,r.status,r.reviewStatus,r.reviewReason,r.reviewedAt);
    }
    private CampusUser current(Principal principal) {
        CampusUser user;
        if (principal instanceof OAuth2AuthenticationToken google && "google".equals(google.getAuthorizedClientRegistrationId())) {
            user = users.findByGoogleSubject(google.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        } else {
            user = users.findByEmail(principal.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        }
        if (!user.enabled) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account is disabled.");
        return user;
    }
    private ItemReport report(Long id) { return reports.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Report not found.")); }
    private ItemReport lockedReport(Long id) { return reports.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Report not found.")); }

    @GetMapping("/health") Map<String,String> health() { return Map.of("status","UP","milestone","1"); }
    @GetMapping("/csrf") Map<String,String> csrf(CsrfToken token) { return Map.of("token",token.getToken(),"headerName",token.getHeaderName()); }
    @GetMapping("/options") Map<String,Object> options() {
        return Map.of(
            "categories", MatchingService.CATEGORIES,
            "subtypesByCategory", MatchingService.SUBTYPES_BY_CATEGORY,
            "locations", MatchingService.LOCATIONS
        );
    }
    @GetMapping("/me") UserView me(Principal p) { CampusUser u=current(p); return new UserView(u.id,u.name,u.role); }
    @GetMapping("/reports") List<ReportView> browse() { return reports.findTop200ByStatusOrderByCreatedAtDesc("OPEN").stream().map(Api::view).toList(); }
    @GetMapping("/me/reports") List<OwnerReportView> mine(Principal p) { return reports.findByOwnerIdOrderByCreatedAtDesc(current(p).id).stream().map(Api::ownedView).toList(); }
    @PostMapping("/reports") @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@Valid @RequestBody ReportInput input, Principal p) {
        if (!MatchingService.CATEGORIES.contains(input.category()) || !MatchingService.LOCATIONS.contains(input.location()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose a listed category and campus location.");
        String subtype = input.subtype() != null && !input.subtype().isBlank() ? input.subtype().strip() : MatchingService.defaultSubtype(input.category());
        if (!MatchingService.isValidSubtype(input.category(), subtype))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a valid subtype for category " + input.category());
        ItemReport r=new ItemReport(current(p).id,new ReportInput(input.kind(), input.title(), input.category(), subtype, input.location(), input.eventDate(), input.description()));
        List<ReportView> duplicates=reports.findByCategoryAndStatus(r.category,"OPEN").stream()
            .filter(x -> MatchingService.possibleDuplicate(r,x)).map(Api::view).toList();
        reports.save(r);
        return Map.of("report",view(r),"possibleDuplicates",duplicates);
    }
    @PutMapping("/reports/{id}") @Transactional
    ReportView edit(@PathVariable Long id, @Valid @RequestBody ReportEditInput input, Principal p) {
        ItemReport r = lockedReport(id);
        CampusUser u = current(p);
        if (!r.ownerId.equals(u.id)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can edit only your own reports.");
        if (!Set.of("OPEN", "REJECTED").contains(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Only open reports can be edited.");
        if (claims.existsByReportId(id)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Reports with existing claims cannot be edited.");
        if (claims.existsByLostReportIdAndStatusIn(id, List.of("PENDING", "APPROVED")))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This report is linked to an active ownership claim.");
        if (!MatchingService.CATEGORIES.contains(input.category()) || !MatchingService.LOCATIONS.contains(input.location()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a listed category and campus location.");
        String subtype = input.subtype() != null && !input.subtype().isBlank() ? input.subtype().strip() : MatchingService.defaultSubtype(input.category());
        if (!MatchingService.isValidSubtype(input.category(), subtype))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a valid subtype for category " + input.category());
        r.title = input.title().strip();
        r.category = input.category();
        r.subtype = subtype;
        r.location = input.location();
        r.eventDate = input.eventDate();
        r.description = input.description().strip();
        r.status = "OPEN";
        r.reviewStatus = "PENDING";
        r.reviewReason = null;
        r.reviewedBy = null;
        r.reviewedAt = null;
        reports.save(r);
        return view(r);
    }
    @DeleteMapping("/reports/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    void delete(@PathVariable Long id, Principal p) {
        ItemReport r = lockedReport(id);
        CampusUser u = current(p);
        if (!r.ownerId.equals(u.id)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can delete only your own reports.");
        if (!Set.of("OPEN", "REJECTED").contains(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Report is already inactive.");
        if (r.approvedClaimId != null || claims.existsByLostReportIdAndStatusIn(id, List.of("PENDING", "APPROVED")))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A claim is being processed for this item. Ask staff to review it before removing the report.");
        r.status = "CANCELLED";
        reports.save(r);
    }
    @GetMapping("/reports/{id}/matches") List<MatchView> matches(@PathVariable Long id, Principal p) {
        ItemReport source=report(id);
        if (!source.ownerId.equals(current(p).id)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"You can request matches for your own reports.");
        if (!"OPEN".equals(source.status)) return List.of();
        return reports.findByCategoryAndStatus(source.category,"OPEN").stream()
            .filter(x -> MatchingService.compatible(source,x))
            .map(x -> {
                var eval = MatchingService.evaluate(source, x);
                return new MatchView(view(x), eval.score(), eval.classification(), eval.explanation());
            })
            .sorted(Comparator.comparingInt(MatchView::score).reversed().thenComparing(m -> m.report().id())).toList();
    }
    @PostMapping("/reports/{id}/claims") @ResponseStatus(HttpStatus.CREATED) @Transactional
    Map<String,Object> claim(@PathVariable Long id, @Valid @RequestBody ClaimInput input, Principal p) {
        ItemReport r=lockedReport(id); CampusUser u=current(p);
        if (!"FOUND".equals(r.kind) || !"OPEN".equals(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT,"Only open found reports can receive claims.");
        if (r.ownerId.equals(u.id)) throw new ResponseStatusException(HttpStatus.CONFLICT,"You cannot claim an item you reported as found.");
        if (claims.existsByReportIdAndClaimantId(id,u.id)) throw new ResponseStatusException(HttpStatus.CONFLICT,"You already have a claim for this item. Check My claims for the decision.");
        if (input.lostReportId() != null) {
            if (!"LOST".equals(reports.kindForId(input.lostReportId()).orElse(null)))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose one of your open lost reports in the same category.");
            ItemReport lost = lockedReport(input.lostReportId());
            if (!lost.ownerId.equals(u.id) || !"LOST".equals(lost.kind) || !"OPEN".equals(lost.status) || !lost.category.equals(r.category))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose one of your open lost reports in the same category.");
        }
        ItemClaim submitted = new ItemClaim(id,u.id,input.privateDetails());
        submitted.lostReportId = input.lostReportId();
        ItemClaim c=claims.saveAndFlush(submitted);
        return Map.of("id",c.id,"status",c.status,"message","Claim submitted. Staff will check your identifying details before approving collection.");
    }
    @GetMapping("/me/claims") List<ClaimView> myClaims(Principal p) {
        return claims.findByClaimantIdOrderByCreatedAtDesc(current(p).id).stream()
            .map(c -> {
                ItemReport found = report(c.reportId);
                boolean approved = Set.of("APPROVED", "HANDED_OVER").contains(c.status);
                Instant handedOverAt = handovers.findByClaimId(c.id).map(h -> h.confirmedAt).orElse(null);
                return new ClaimView(c.id,view(found),c.status,c.privateDetails,c.createdAt,c.reviewReason,c.reviewedAt,
                    c.lostReportId,approved ? found.custodyLocation : null,handedOverAt);
            }).toList();
    }
}

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(org.springframework.orm.ObjectOptimisticLockingFailureException.class)
    ResponseEntity<Map<String,String>> changed() {
        return ResponseEntity.status(409).body(Map.of("message", "This record changed during review. Refresh and try again."));
    }
    @ExceptionHandler(ResponseStatusException.class) ResponseEntity<Map<String,String>> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("message",Objects.requireNonNullElse(e.getReason(),"Request failed.")));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class) ResponseEntity<Map<String,String>> invalid(MethodArgumentNotValidException e) {
        var error=e.getBindingResult().getFieldErrors().stream().findFirst();
        return ResponseEntity.badRequest().body(Map.of("message",error.map(x -> x.getField()+": "+x.getDefaultMessage()).orElse("Invalid input.")));
    }
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ResponseEntity<Map<String,String>> unreadable() { return ResponseEntity.badRequest().body(Map.of("message","Check the request fields and date format.")); }
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String,String>> duplicate() { return ResponseEntity.status(409).body(Map.of("message","This account or claim already exists.")); }
}
