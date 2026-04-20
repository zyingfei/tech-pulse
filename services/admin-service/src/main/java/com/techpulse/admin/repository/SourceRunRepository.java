package com.techpulse.admin.repository;

import com.techpulse.admin.model.SourceRun;
import com.techpulse.admin.model.SourceRunStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SourceRunRepository extends JpaRepository<SourceRun, String> {

    Optional<SourceRun> findFirstBySourceOrderByStartedAtDesc(String source);

    List<SourceRun> findBySourceAndStatus(String source, SourceRunStatus status);
}
