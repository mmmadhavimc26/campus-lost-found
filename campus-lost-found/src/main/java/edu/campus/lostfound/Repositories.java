package edu.campus.lostfound;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;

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
    List<ItemReport> findTop200ByOrderByCreatedAtDesc();
    List<ItemReport> findTop200ByStatusOrderByCreatedAtDesc(String status);
    List<ItemReport> findByOwnerIdOrderByCreatedAtDesc(Long id);
    List<ItemReport> findByCategoryAndStatus(String category, String status);
}
interface Claims extends JpaRepository<ItemClaim, Long> {
    boolean existsByReportId(Long reportId);
    boolean existsByReportIdAndClaimantId(Long report, Long user);
    List<ItemClaim> findByClaimantIdOrderByCreatedAtDesc(Long user);
}
