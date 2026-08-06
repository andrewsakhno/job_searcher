package com.jobsearcher.repository;

import com.jobsearcher.model.Markup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MarkupRepository extends JpaRepository<Markup, Long> {

    List<Markup> findAllByOrderByNameAsc();
}
