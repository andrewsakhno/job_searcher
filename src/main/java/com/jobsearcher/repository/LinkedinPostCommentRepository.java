package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinPostComment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface LinkedinPostCommentRepository extends JpaRepository<LinkedinPostComment, Long> {

    List<LinkedinPostComment> findByPostIdOrderByPositionAsc(Long postId);

    List<LinkedinPostComment> findByPostIdInOrderByPostIdAscPositionAsc(Collection<Long> postIds);

    @Transactional
    void deleteByPostId(Long postId);
}
