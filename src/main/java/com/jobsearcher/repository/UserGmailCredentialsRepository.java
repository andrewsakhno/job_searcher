package com.jobsearcher.repository;

import com.jobsearcher.model.UserGmailCredentials;
import org.springframework.data.jpa.repository.JpaRepository;

/** Spring Data JPA access to {@code user_gmail_credentials}, keyed by the owning {@code Long userId}. */
public interface UserGmailCredentialsRepository extends JpaRepository<UserGmailCredentials, Long> {
}
