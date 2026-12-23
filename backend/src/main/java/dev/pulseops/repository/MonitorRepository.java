package dev.pulseops.repository;

import org.springframework.data.jpa.repository.Modifying;
import dev.pulseops.entity.Monitor;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MonitorRepository extends JpaRepository<Monitor, Long> {
    List<Monitor> findByProjectId(Long projectId);
    Optional<Monitor> findByIdAndProjectId(Long id, Long projectId);

    /** Loads the project and its owner too, so the result is usable outside a transaction. */
    @Query("SELECT m FROM Monitor m JOIN FETCH m.project p JOIN FETCH p.user WHERE m.id = :id")
    Optional<Monitor> findWithProjectAndOwnerById(Long id);

    @Query("SELECT m FROM Monitor m WHERE m.active = true AND " +
           "(m.nextCheckAt IS NULL OR m.nextCheckAt <= :now) ORDER BY m.id")
    List<Monitor> findDueMonitors(Instant now);

    /** Returns 1 if this caller claimed the check, 0 if another instance got there first. */
    @Modifying
    @Query("UPDATE Monitor m SET m.nextCheckAt = :next WHERE m.id = :id AND " +
           "(m.nextCheckAt IS NULL OR m.nextCheckAt <= :now)")
    int claimCheck(Long id, Instant now, Instant next);

    @Modifying
    @Query("UPDATE Monitor m SET m.nextCheckAt = NULL WHERE m.id = :id")
    void makeDue(Long id);

    @Modifying
    @Query("UPDATE Monitor m SET m.lastCheckedAt = :checkedAt WHERE m.id = :id")
    void updateLastCheckedAt(Long id, Instant checkedAt);

    List<Monitor> findByActiveTrue();

    long countByProjectId(Long projectId);
}
