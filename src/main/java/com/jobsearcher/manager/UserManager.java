package com.jobsearcher.manager;

import com.jobsearcher.model.User;
import com.jobsearcher.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** Thin {@code @Transactional} wrapper over {@link UserRepository}, matching this codebase's
 *  manager-wraps-repository convention (e.g. {@code NoteManager}, {@code JsPropertyManager}). */
@Service
@Transactional
public class UserManager {

    private final UserRepository repository;

    public UserManager(UserRepository repository) {
        this.repository = repository;
    }

    public Optional<User> findById(Long id) {
        return repository.findById(id);
    }

    public boolean existsById(Long id) {
        return repository.existsById(id);
    }

    public User save(User user) {
        return repository.save(user);
    }

    /** Number of user rows — used by {@code DefaultUserSeeder} to decide whether to seed the single row. */
    public long count() {
        return repository.count();
    }

    /**
     * Resolves the real auto-increment id of the one seeded user — the runtime replacement for the old
     * compile-time {@code DefaultUser.ID} String constant now that {@link User#getId()} is a DB-assigned
     * {@code Long}. Single-tenant for now: there is exactly one row, so this simply returns its id
     * (first of {@code findAll()}). Deliberately <em>not</em> a general multi-user lookup — a future auth
     * rollout would resolve the id from the session instead.
     *
     * @throws IllegalStateException if no user row exists yet (should never happen after
     *                               {@code DefaultUserSeeder} has run at startup)
     */
    @Transactional(readOnly = true)
    public Long getDefaultUserId() {
        return repository.findAll().stream()
                .findFirst()
                .map(User::getId)
                .orElseThrow(() -> new IllegalStateException(
                        "No users row exists — DefaultUserSeeder should have created one at startup"));
    }
}
