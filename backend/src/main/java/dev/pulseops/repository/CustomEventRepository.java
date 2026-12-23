package dev.pulseops.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import dev.pulseops.entity.CustomEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface CustomEventRepository extends JpaRepository<CustomEvent, Long> {
    List<CustomEvent> findByProjectIdOrderByCreatedAtDesc(Long projectId, Pageable pageable);

    @Modifying
    @Query("DELETE FROM CustomEvent e WHERE e.project.id = :projectId")
    void deleteByProjectId(Long projectId);
}
