package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinReplyRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LinkedinReplyRuleRepository extends JpaRepository<LinkedinReplyRule, Long> {

    List<LinkedinReplyRule> findAllByOrderByCreatedAtAsc();
}
