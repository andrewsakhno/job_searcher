package com.jobsearcher.manager;

import com.jobsearcher.model.UserGmailCredentials;
import com.jobsearcher.repository.UserGmailCredentialsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/** {@code @Transactional} wrapper over {@link UserGmailCredentialsRepository}: the per-user Gmail login (address + app password). */
@Service
@Transactional
public class UserGmailCredentialsManager {

    private final UserGmailCredentialsRepository repository;

    public UserGmailCredentialsManager(UserGmailCredentialsRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<UserGmailCredentials> findComplete(Long userId) {
        return repository.findById(userId).filter(UserGmailCredentials::isComplete);
    }

    public UserGmailCredentials save(Long userId, String email, String appPassword) {
        UserGmailCredentials row = repository.findById(userId).orElseGet(() -> new UserGmailCredentials(userId));
        row.setEmail(email);
        row.setAppPassword(appPassword);
        row.setUpdatedAt(LocalDateTime.now());
        return repository.save(row);
    }

    public void clear(Long userId) {
        repository.deleteById(userId);
    }

    @Transactional(readOnly = true)
    public boolean isConnected(Long userId) {
        return findComplete(userId).isPresent();
    }
}
