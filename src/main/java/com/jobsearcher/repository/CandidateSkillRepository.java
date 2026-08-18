package com.jobsearcher.repository;

import com.jobsearcher.model.CandidateSkill;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** CRUD for {@link CandidateSkill} — the {@code /profile} "Skills" tab table. */
public interface CandidateSkillRepository extends JpaRepository<CandidateSkill, Long> {

    /** Newest-first, for the "Skills" tab's infinite-scroll table. */
    Page<CandidateSkill> findAllByOrderByIdDesc(Pageable pageable);

    /** Every skill name, for {@code VectorMatchService}/{@code SkillGapService} scoring. */
    List<CandidateSkill> findAllByOrderByIdAsc();

    boolean existsBySkillIgnoreCase(String skill);
}
