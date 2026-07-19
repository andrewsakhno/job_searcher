package com.jobsearcher.model;

/**
 * Placeholder single-tenant owner for rows created before real (Google/Firebase) auth exists.
 * Every row on the surrogate-PK sync tables (job_postings, notes, archived_vacancies,
 * generated_cvs) is stamped with this id so a future multi-user rollout only has to change where
 * the id comes from, not the data model.
 */
public final class DefaultUser {
    public static final String ID = "default-user";
    private DefaultUser() {}
}
