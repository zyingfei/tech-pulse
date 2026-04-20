package com.techpulse.admin.repository;

import com.techpulse.admin.model.Artifact;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ArtifactRepository extends JpaRepository<Artifact, String> {
    List<Artifact> findBySourceRunId(String sourceRunId);
}
