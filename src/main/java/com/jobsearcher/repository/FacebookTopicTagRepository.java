package com.jobsearcher.repository;

import com.jobsearcher.model.FacebookTopicTag;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FacebookTopicTagRepository extends JpaRepository<FacebookTopicTag, Long> {

    Optional<FacebookTopicTag> findByText(String text);

    List<FacebookTopicTag> findAllByOrderByIdDesc();
}
