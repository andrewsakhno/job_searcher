package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinReplyRule;
import com.jobsearcher.repository.LinkedinReplyRuleRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * CRUD around {@link LinkedinReplyRule} — kept separate from
 * {@link com.jobsearcher.service.LinkedinChatReplyService} (which only ever reads {@link #findAll()}
 * to fold rules into its prompt) so the reply-drafting service depends on this narrow read path
 * rather than the raw repository, and the management endpoints don't need to reach into the
 * drafting service at all.
 */
@Component
public class LinkedinReplyRuleManager {

    private final LinkedinReplyRuleRepository repository;

    public LinkedinReplyRuleManager(LinkedinReplyRuleRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public List<LinkedinReplyRule> findAll() {
        return repository.findAllByOrderByCreatedAtAsc();
    }

    @Transactional
    public LinkedinReplyRule create(String situation, String guidance) {
        return repository.save(new LinkedinReplyRule(situation, guidance));
    }

    @Transactional
    public LinkedinReplyRule update(Long id, String situation, String guidance) {
        LinkedinReplyRule rule = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("No LinkedinReplyRule with id " + id));
        rule.setSituation(situation);
        rule.setGuidance(guidance);
        return rule;
    }

    @Transactional
    public void delete(Long id) {
        repository.deleteById(id);
    }
}
