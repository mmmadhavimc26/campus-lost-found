package edu.campus.lostfound;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;

interface Users extends JpaRepository<CampusUser, Long> {
    Optional<CampusUser> findByEmail(String email);
    Optional<CampusUser> findByGoogleSubject(String subject);
    boolean existsByEmail(String email);
    boolean existsByEmailAndRole(String email, String role);
    boolean existsByRoleAndEnabledTrue(String role);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from CampusUser user where user.id = :id")
    Optional<CampusUser> lockById(Long id);
}
interface AdminRecoveryCodes extends JpaRepository<AdminRecoveryCode, Long> {
    Optional<AdminRecoveryCode> findByUserIdAndCodeHashAndUsedAtIsNull(Long userId, String codeHash);
    long countByUserIdAndUsedAtIsNull(Long userId);
}
interface Reports extends JpaRepository<ItemReport, Long> {
    @Query("select report.kind from ItemReport report where report.id = :id")
    Optional<String> kindForId(Long id);
    List<ItemReport> findTop200ByOrderByCreatedAtDesc();
    List<ItemReport> findTop200ByStatusOrderByCreatedAtDesc(String status);
    List<ItemReport> findByOwnerIdOrderByCreatedAtDesc(Long id);
    List<ItemReport> findByCategoryAndStatus(String category, String status);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select report from ItemReport report where report.id = :id")
    Optional<ItemReport> lockById(Long id);
    @Query("select report from ItemReport report where :filter = 'ALL' or report.status = :filter or (:filter = 'REVIEW' and report.reviewStatus = 'PENDING' and report.status = 'OPEN')")
    List<ItemReport> findForAdmin(String filter, Pageable page);
}
interface Claims extends JpaRepository<ItemClaim, Long> {
    @Query("select claim.reportId from ItemClaim claim where claim.id = :id")
    Optional<Long> reportIdForClaim(Long id);
    boolean existsByReportId(Long reportId);
    boolean existsByReportIdAndClaimantId(Long report, Long user);
    List<ItemClaim> findByClaimantIdOrderByCreatedAtDesc(Long user);
    List<ItemClaim> findByReportIdOrderByCreatedAtAsc(Long reportId);
    boolean existsByLostReportIdAndStatusIn(Long lostReportId, Collection<String> statuses);
    boolean existsByLostReportIdAndStatus(Long lostReportId, String status);
    @Query("select claim from ItemClaim claim where :filter = 'ALL' or claim.status = :filter")
    List<ItemClaim> findForAdmin(String filter, Pageable page);
}
interface ItemEvents extends JpaRepository<ItemEvent, Long> {
    List<ItemEvent> findByReportIdOrderByCreatedAtAscIdAsc(Long reportId);
}
interface Handovers extends JpaRepository<ItemHandover, Long> {
    Optional<ItemHandover> findByReportId(Long reportId);
    Optional<ItemHandover> findByClaimId(Long claimId);
}
