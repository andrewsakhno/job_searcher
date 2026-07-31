package com.jobsearcher.repository;

import com.jobsearcher.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

/** Spring Data JPA access to the {@code users} table, keyed by the auto-increment {@code Long} id. */
public interface UserRepository extends JpaRepository<User, Long> {
}
