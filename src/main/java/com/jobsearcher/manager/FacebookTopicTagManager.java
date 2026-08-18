package com.jobsearcher.manager;

import com.jobsearcher.model.FacebookTopicTag;
import com.jobsearcher.repository.FacebookTopicTagRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Backs the FB Groups page's "Ключевые темы" table — see {@link FacebookTopicTag}. */
@Component
public class FacebookTopicTagManager {

    private final FacebookTopicTagRepository repository;

    public FacebookTopicTagManager(FacebookTopicTagRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public List<FacebookTopicTag> findAll() {
        return repository.findAllByOrderByIdDesc();
    }

    /** Inserts a new tag, or flips {@link FacebookTopicTag#isPositive()} on the existing row for the same text. */
    @Transactional
    public FacebookTopicTag upsert(String text, boolean positive, String postText) {
        FacebookTopicTag tag = repository.findByText(text).orElseGet(() -> new FacebookTopicTag(text, positive, postText));
        tag.setPositive(positive);
        return repository.save(tag);
    }

    /** @return false if no tag with this id existed. */
    @Transactional
    public boolean delete(Long id) {
        if (!repository.existsById(id)) {
            return false;
        }
        repository.deleteById(id);
        return true;
    }
}
