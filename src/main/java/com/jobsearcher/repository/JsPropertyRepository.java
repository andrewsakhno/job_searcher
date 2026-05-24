package com.jobsearcher.repository;

import com.jobsearcher.model.JsProperty;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JsPropertyRepository extends JpaRepository<JsProperty, String> {
}
