package edu.campus.lostfound;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:adminreview;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "app.seed-demo=false", "app.demo-login-enabled=false"
})
@AutoConfigureMockMvc
class AdminReviewTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Users users;
    @Autowired Reports reports;
    @Autowired Claims claims;
    @Autowired ItemEvents events;
    @Autowired Handovers handovers;
    @Autowired AdminRecoveryCodes recoveryCodes;
    @Autowired JdbcTemplate jdbc;
    CampusUser staff, secondStaff, finder, mayank, other;

    @BeforeEach
    void resetRecords() {
        jdbc.update("UPDATE reports SET approved_claim_id = NULL");
        handovers.deleteAll(); events.deleteAll(); claims.deleteAll(); reports.deleteAll(); recoveryCodes.deleteAll(); users.deleteAll();
        staff = account("Staff One", "staff@example.test", "ADMIN");
        secondStaff = account("Staff Two", "staff2@example.test", "ADMIN");
        finder = account("Finder", "finder@example.test", "STUDENT");
        mayank = account("Mayank", "mayank@example.test", "STUDENT");
        other = account("Test", "test@example.test", "STUDENT");
    }

    private CampusUser account(String name, String email, String role) {
        CampusUser user = new CampusUser(name, email, "UNUSED");
        user.role = role;
        return users.saveAndFlush(user);
    }

    private ItemReport report(String kind, CampusUser owner) {
        return reports.saveAndFlush(new ItemReport(owner.id, new Api.ReportInput(kind, "Black backpack", "BAGS", "BACKPACK",
            "LIBRARY", LocalDate.now(), "A black backpack beside the library desk")));
    }

    private ItemClaim claim(ItemReport found, CampusUser owner, Long lostId) {
        ItemClaim claim = new ItemClaim(found.id, owner.id, "Hidden green stitching inside the left pocket.");
        claim.lostReportId = lostId;
        return claims.saveAndFlush(claim);
    }

    private MvcResult postAs(String path, Object body, CampusUser admin) throws Exception {
        return mvc.perform(post(path).with(user(admin.email).roles(admin.role)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andReturn();
    }

    private Map<String, Object> decision(String action, long version) {
        return Map.of("decision", action, "reason", "Identifying details checked against the item.", "version", version);
    }

    private MvcResult decideClaim(ItemClaim claim, String action) throws Exception {
        return postAs("/api/admin/claims/" + claim.id + "/decision", decision(action, claims.findById(claim.id).orElseThrow().version), staff);
    }

    private Map<String, Object> collection(ItemClaim claim) {
        return Map.of("claimId", claim.id, "version", claims.findById(claim.id).orElseThrow().version,
            "confirmed", true, "note", "Item physically handed to the verified owner at the security desk.");
    }

    @Test
    void reportsAppearImmediatelyAndRejectionReasonsStayPrivateToTheirOwner() throws Exception {
        ItemReport found = report("FOUND", finder);
        mvc.perform(get("/api/reports")).andExpect(status().isOk()).andExpect(jsonPath("$[0].reviewStatus").value("PENDING"));
        assertThat(postAs("/api/admin/reports/" + found.id + "/decision", decision("APPROVE", found.version), staff)
            .getResponse().getStatus()).isEqualTo(200);
        ItemReport approved = reports.findById(found.id).orElseThrow();
        assertThat(approved.status).isEqualTo("OPEN");
        assertThat(approved.reviewStatus).isEqualTo("APPROVED");
        assertThat(postAs("/api/admin/reports/" + found.id + "/decision", decision("REJECT", approved.version), staff)
            .getResponse().getStatus()).isEqualTo(200);
        mvc.perform(get("/api/reports")).andExpect(content().json("[]"));
        mvc.perform(get("/api/me/reports").with(user(finder.email)))
            .andExpect(jsonPath("$[0].status").value("REJECTED"))
            .andExpect(jsonPath("$[0].decisionReason").value("Identifying details checked against the item."));
        assertThat(events.findByReportIdOrderByCreatedAtAscIdAsc(found.id)).hasSize(2);
    }

    @Test
    void rejectingAFoundReportAlsoRejectsItsPendingClaimsWithReasons() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemClaim claim = claim(found, mayank, null);
        assertThat(postAs("/api/admin/reports/" + found.id + "/decision", decision("REJECT", found.version), staff)
            .getResponse().getStatus()).isEqualTo(200);
        assertThat(claims.findById(claim.id).orElseThrow().status).isEqualTo("REJECTED");
        mvc.perform(get("/api/me/claims").with(user(mayank.email)))
            .andExpect(jsonPath("$[0].decisionReason").value(org.hamcrest.Matchers.startsWith("The found-item report was rejected.")));
    }

    @Test
    void approvalReservesOneClaimAndLeavesBothReportsOpenUntilHandover() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemReport lost = report("LOST", mayank);
        ItemClaim winner = claim(found, mayank, lost.id);
        ItemClaim competing = claim(found, other, null);
        assertThat(decideClaim(winner, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        assertThat(decideClaim(competing, "APPROVE").getResponse().getStatus()).isEqualTo(409);
        assertThat(reports.findById(found.id).orElseThrow().status).isEqualTo("OPEN");
        assertThat(reports.findById(lost.id).orElseThrow().status).isEqualTo("OPEN");
        assertThat(claims.findById(winner.id).orElseThrow().status).isEqualTo("APPROVED");
        assertThat(handovers.count()).isZero();
        assertThat(postAs("/api/admin/reports/" + found.id + "/decision",
            decision("REJECT", reports.findById(found.id).orElseThrow().version), staff).getResponse().getStatus()).isEqualTo(409);
        mvc.perform(get("/api/admin/reports/" + found.id).with(user(staff.email).roles("ADMIN")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.claims.length()").value(2));
    }

    @Test
    void claimDecisionsRequireReasonsAndOnlyTheClaimantSeesTheirDetailsAndReason() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemClaim claim = claim(found, mayank, null);
        assertThat(postAs("/api/admin/claims/" + claim.id + "/decision",
            Map.of("decision", "REJECT", "reason", " ", "version", claim.version), staff).getResponse().getStatus()).isEqualTo(400);
        assertThat(decideClaim(claim, "REJECT").getResponse().getStatus()).isEqualTo(200);
        mvc.perform(get("/api/me/claims").with(user(mayank.email)))
            .andExpect(jsonPath("$[0].status").value("REJECTED")).andExpect(jsonPath("$[0].decisionReason").isString());
        mvc.perform(get("/api/me/claims").with(user(finder.email))).andExpect(content().json("[]"));
        mvc.perform(get("/api/me/claims").with(user(other.email))).andExpect(content().json("[]"));
        mvc.perform(get("/api/reports"))
            .andExpect(jsonPath("$[0].privateDetails").doesNotExist()).andExpect(jsonPath("$[0].decisionReason").doesNotExist());
    }

    @Test
    void custodyAndConfirmedHandoverRecoverLinkedReportsAndRejectRemainingClaimsExactlyOnce() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemReport lost = report("LOST", mayank);
        ItemClaim winner = claim(found, mayank, lost.id);
        ItemClaim competing = claim(found, other, null);
        assertThat(postAs("/api/admin/reports/" + found.id + "/custody",
            Map.of("location", "Security locker B", "note", "Item received from the finder.", "version", found.version), staff).getResponse().getStatus()).isEqualTo(200);
        assertThat(postAs("/api/admin/reports/" + found.id + "/custody",
            Map.of("location", "Main gate counter", "note", "Moved for the arranged collection.", "version", reports.findById(found.id).orElseThrow().version), secondStaff)
            .getResponse().getStatus()).isEqualTo(200);
        assertThat(decideClaim(winner, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        var input = collection(winner);
        var unconfirmed = new java.util.HashMap<>(input);
        unconfirmed.put("confirmed", false);
        assertThat(postAs("/api/admin/reports/" + found.id + "/handover", unconfirmed, staff).getResponse().getStatus()).isEqualTo(400);
        var first = postAs("/api/admin/reports/" + found.id + "/handover", input, staff);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        var retry = postAs("/api/admin/reports/" + found.id + "/handover", input, secondStaff);
        assertThat(retry.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(retry.getResponse().getContentAsString()).path("id"))
            .isEqualTo(json.readTree(first.getResponse().getContentAsString()).path("id"));
        assertThat(handovers.count()).isEqualTo(1);
        assertThat(reports.findById(found.id).orElseThrow().status).isEqualTo("RECOVERED");
        assertThat(reports.findById(lost.id).orElseThrow().status).isEqualTo("RECOVERED");
        assertThat(claims.findById(winner.id).orElseThrow().status).isEqualTo("HANDED_OVER");
        assertThat(claims.findById(competing.id).orElseThrow().status).isEqualTo("REJECTED");
        assertThat(events.findByReportIdOrderByCreatedAtAscIdAsc(found.id)).extracting(event -> event.action)
            .contains("ITEM_RECEIVED", "ITEM_MOVED").containsOnlyOnce("ITEM_HANDED_OVER");
        mvc.perform(get("/api/reports")).andExpect(content().json("[]"));
        mvc.perform(get("/api/me/claims").with(user(mayank.email)))
            .andExpect(jsonPath("$[0].handedOverAt").isString()).andExpect(jsonPath("$[0].collectionLocation").value("Main gate counter"));
        assertThat(postAs("/api/admin/reports/" + found.id + "/handover", collection(competing), staff)
            .getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void approvalCanBeRevokedWithAReasonBeforeAnotherClaimIsApproved() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemClaim first = claim(found, mayank, null);
        ItemClaim second = claim(found, other, null);
        assertThat(decideClaim(first, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        assertThat(decideClaim(first, "REJECT").getResponse().getStatus()).isEqualTo(200);
        assertThat(reports.findById(found.id).orElseThrow().approvedClaimId).isNull();
        assertThat(decideClaim(second, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        assertThat(reports.findById(found.id).orElseThrow().approvedClaimId).isEqualTo(second.id);
        assertThat(handovers.count()).isZero();
    }

    @Test
    void staleDecisionsCannotOverwriteNewerReviews() throws Exception {
        ItemReport found = report("FOUND", finder);
        var stale = decision("REJECT", found.version);
        assertThat(postAs("/api/admin/reports/" + found.id + "/decision", decision("APPROVE", found.version), staff)
            .getResponse().getStatus()).isEqualTo(200);
        assertThat(postAs("/api/admin/reports/" + found.id + "/decision", stale, secondStaff).getResponse().getStatus()).isEqualTo(409);
        ItemClaim claim = claim(found, mayank, null);
        var oldClaim = decision("REJECT", claim.version);
        assertThat(decideClaim(claim, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        assertThat(postAs("/api/admin/claims/" + claim.id + "/decision", oldClaim, secondStaff).getResponse().getStatus()).isEqualTo(409);
        assertThat(claims.findById(claim.id).orElseThrow().status).isEqualTo("APPROVED");
    }

    @Test
    void concurrentCompetingApprovalsProduceOneWinner() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemClaim first = claim(found, mayank, null);
        ItemClaim second = claim(found, other, null);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> postAs("/api/admin/claims/" + first.id + "/decision", decision("APPROVE", first.version), staff).getResponse().getStatus());
            var two = executor.submit(() -> postAs("/api/admin/claims/" + second.id + "/decision", decision("APPROVE", second.version), secondStaff).getResponse().getStatus());
            assertThat(List.of(one.get(), two.get())).containsExactlyInAnyOrder(200, 409);
        } finally { executor.shutdownNow(); }
        assertThat(claims.findByReportIdOrderByCreatedAtAsc(found.id).stream().filter(claim -> "APPROVED".equals(claim.status)).count()).isEqualTo(1);
    }

    @Test
    void concurrentHandoverRetriesProduceOneReceiptAndOneHistoryEntry() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemClaim claim = claim(found, mayank, null);
        assertThat(decideClaim(claim, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        var input = collection(claim);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> postAs("/api/admin/reports/" + found.id + "/handover", input, staff));
            var two = executor.submit(() -> postAs("/api/admin/reports/" + found.id + "/handover", input, secondStaff));
            assertThat(one.get().getResponse().getStatus()).isEqualTo(200);
            assertThat(two.get().getResponse().getStatus()).isEqualTo(200);
        } finally { executor.shutdownNow(); }
        assertThat(handovers.count()).isEqualTo(1);
        assertThat(events.findByReportIdOrderByCreatedAtAscIdAsc(found.id)).extracting(event -> event.action).containsOnlyOnce("ITEM_HANDED_OVER");
    }

    @Test
    void activeApprovedClaimsPreventOwnersFromCancellingTheReports() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemReport lost = report("LOST", mayank);
        ItemClaim claim = claim(found, mayank, lost.id);
        assertThat(decideClaim(claim, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        mvc.perform(delete("/api/reports/" + found.id).with(user(finder.email)).with(csrf())).andExpect(status().isConflict());
        mvc.perform(delete("/api/reports/" + lost.id).with(user(mayank.email)).with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void studentsAndAnonymousUsersCannotReadOrPerformAdminReviews() throws Exception {
        ItemReport found = report("FOUND", finder);
        mvc.perform(get("/api/admin/reports")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/reports/" + found.id).with(user(mayank.email).roles("STUDENT"))).andExpect(status().isForbidden());
        assertThat(postAs("/api/admin/reports/" + found.id + "/decision", decision("REJECT", found.version), mayank)
            .getResponse().getStatus()).isEqualTo(403);
        mvc.perform(post("/api/admin/reports/" + found.id + "/decision").with(user(staff.email).roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(decision("APPROVE", found.version))))
            .andExpect(status().isForbidden());
        staff.enabled = false; users.saveAndFlush(staff);
        mvc.perform(get("/api/admin/claims").with(user(staff.email).roles("ADMIN"))).andExpect(status().isForbidden());
    }

    @Test
    void studentsCanLinkOnlyTheirOwnOpenLostReportInTheSameCategory() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemReport wrongOwner = report("LOST", other);
        var evidence = "Hidden green stitching inside the left pocket.";
        mvc.perform(post("/api/reports/" + found.id + "/claims").with(user(mayank.email)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new Api.ClaimInput(evidence, wrongOwner.id))))
            .andExpect(status().isBadRequest());
        ItemReport own = report("LOST", mayank);
        mvc.perform(post("/api/reports/" + found.id + "/claims").with(user(mayank.email)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new Api.ClaimInput(evidence, own.id))))
            .andExpect(status().isCreated());
        assertThat(claims.findAll().get(0).lostReportId).isEqualTo(own.id);
    }

    @Test
    void twoFoundItemsCannotBothBeApprovedForTheSameLostReport() throws Exception {
        ItemReport lost = report("LOST", mayank);
        ItemReport firstFound = report("FOUND", finder);
        ItemReport secondFound = report("FOUND", other);
        ItemClaim first = claim(firstFound, mayank, lost.id);
        ItemClaim second = claim(secondFound, mayank, lost.id);
        assertThat(decideClaim(first, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        assertThat(decideClaim(second, "APPROVE").getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void failedHandoverLeavesTheFoundItemAndClaimUnchanged() throws Exception {
        ItemReport found = report("FOUND", finder);
        ItemReport lost = report("LOST", mayank);
        ItemClaim claim = claim(found, mayank, lost.id);
        assertThat(decideClaim(claim, "APPROVE").getResponse().getStatus()).isEqualTo(200);
        lost.status = "CANCELLED"; reports.saveAndFlush(lost);
        assertThat(postAs("/api/admin/reports/" + found.id + "/handover", collection(claim), staff).getResponse().getStatus()).isEqualTo(409);
        assertThat(reports.findById(found.id).orElseThrow().status).isEqualTo("OPEN");
        assertThat(claims.findById(claim.id).orElseThrow().status).isEqualTo("APPROVED");
        assertThat(handovers.count()).isZero();
    }
}
