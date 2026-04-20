package com.techpulse.admin.repository;

import com.techpulse.admin.model.SourceRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SourceRunRepository extends JpaRepository<SourceRun, String> {
}
