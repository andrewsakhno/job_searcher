package com.jobsearcher.android.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.dao.VacancyDao;
import com.jobsearcher.android.db.entity.VacancyEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Applies {@code "vacancy"} records to the {@code vacancies} table. */
public class VacancyApplier implements EntityApplier {

    public static final String ENTITY = "vacancy";

    private final List<VacancyEntity> created = new ArrayList<>();

    @Override
    public String entity() {
        return ENTITY;
    }

    @Override
    public Map<String, String> companionFields() {
        return Map.of("markedAt", "marked");
    }

    @Override
    public boolean apply(AppDatabase db, String key, JsonObject fields, boolean full) {
        VacancyDao dao = db.vacancyDao();
        VacancyEntity e = dao.findByJobId(key);
        boolean isNew = false;
        if (e == null) {
            // A partial for a row we don't hold has nothing to merge into; the next reconcile sends a FULL.
            if (!full) return false;
            e = new VacancyEntity();
            e.jobId = key;
            isNew = true;
        }
        for (Map.Entry<String, JsonElement> f : fields.entrySet()) {
            assign(e, f.getKey(), f.getValue());
        }
        // A complete snapshot means the webapp has the row (again): clear the "no longer available" styling.
        if (full) e.removedRemotely = null;
        if (isNew) {
            dao.upsertAll(Collections.singletonList(e));
            created.add(e);
        } else {
            dao.update(e);
        }
        return isNew;
    }

    @Override
    public void delete(AppDatabase db, String key) {
        VacancyDao dao = db.vacancyDao();
        VacancyEntity e = dao.findByJobId(key);
        if (e == null) return;
        // Two-stage removal, as before: first mark the pill red ("no longer available") so a vacancy the
        // user is reading doesn't vanish; a second delete (next reconcile) removes it for good.
        if (Boolean.TRUE.equals(e.removedRemotely)) {
            dao.deleteByJobIds(Collections.singletonList(key));
        } else {
            dao.markRemovedRemotely(Collections.singletonList(key));
        }
    }

    /** Vacancies created since the last call (for the "new vacancies" notification). */
    public List<VacancyEntity> takeCreated() {
        List<VacancyEntity> out = new ArrayList<>(created);
        created.clear();
        return out;
    }

    private static void assign(VacancyEntity e, String field, JsonElement v) {
        switch (field) {
            case "title": e.title = JsonFields.string(v); break;
            case "company": e.company = JsonFields.string(v); break;
            case "locations": e.locations = JsonFields.joined(v, ", "); break;
            case "url": e.url = JsonFields.string(v); break;
            case "source": e.source = JsonFields.string(v); break;
            case "subSource": e.subSource = JsonFields.string(v); break;
            case "salary": e.salary = JsonFields.string(v); break;
            case "skills": e.skills = JsonFields.joined(v, ", "); break;
            case "discoveredAt": e.discoveredAt = JsonFields.string(v); break;
            case "appliedAt": e.appliedAt = JsonFields.string(v); break;
            case "dismissed": e.dismissed = JsonFields.bool(v); break;
            case "recruiter": e.recruiter = JsonFields.string(v); break;
            case "lastModifiedAt": e.lastModifiedAt = JsonFields.string(v); break;
            case "duplicateOf": e.duplicateOf = JsonFields.string(v); break;
            case "postedAtLabel": e.postedAtLabel = JsonFields.string(v); break;
            case "cvMatchScore": e.cvMatchScore = JsonFields.integer(v); break;
            case "cvMatchMatches": e.cvMatchMatches = JsonFields.joined(v, "\n"); break;
            case "cvMatchDifferences": e.cvMatchDifferences = JsonFields.joined(v, "\n"); break;
            case "cvMatchComputedAt": e.cvMatchComputedAt = JsonFields.string(v); break;
            case "cvMatchVectorScore": e.cvMatchVectorScore = JsonFields.integer(v); break;
            case "cvMatchVectorMissingSkills": e.cvMatchVectorMissingSkills = JsonFields.joined(v, "\n"); break;
            case "cvMatchVectorComputedAt": e.cvMatchVectorComputedAt = JsonFields.string(v); break;
            case "marked": e.marked = JsonFields.bool(v); break;
            case "markedAt": e.markedAt = JsonFields.string(v); break;
            case "recommended": e.recommended = JsonFields.bool(v); break;
            case "imported": e.imported = JsonFields.bool(v); break;
            case "id": e.serverId = JsonFields.longValue(v); break;
            default: break; // jobId (the key) and anything this build doesn't know about
        }
    }
}
