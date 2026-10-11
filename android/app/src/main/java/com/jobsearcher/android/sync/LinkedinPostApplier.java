package com.jobsearcher.android.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.dao.LinkedinPostDao;
import com.jobsearcher.android.db.entity.LinkedinPostEntity;

import java.util.Collections;
import java.util.Map;

/** Applies {@code "linkedin_post"} records (post + embedded comment tree) to the {@code linkedin_posts} table. */
public class LinkedinPostApplier implements EntityApplier {

    public static final String ENTITY = "linkedin_post";

    @Override
    public String entity() {
        return ENTITY;
    }

    @Override
    public boolean apply(AppDatabase db, String key, JsonObject fields, boolean full) {
        long id;
        try {
            id = Long.parseLong(key);
        } catch (NumberFormatException e) {
            return false;
        }
        LinkedinPostDao dao = db.linkedinPostDao();

        if (Boolean.TRUE.equals(JsonFields.bool(fields.get("deleted")))) {
            dao.deleteById(id);
            return false;
        }

        LinkedinPostEntity e = dao.findById(id);
        boolean isNew = false;
        if (e == null) {
            if (!full) return false;
            e = new LinkedinPostEntity();
            e.id = id;
            isNew = true;
        }
        for (Map.Entry<String, JsonElement> f : fields.entrySet()) {
            assign(e, f.getKey(), f.getValue());
        }
        if (isNew) {
            dao.insertAll(Collections.singletonList(e));
        } else {
            dao.update(e);
        }
        return isNew;
    }

    @Override
    public void delete(AppDatabase db, String key) {
        try {
            db.linkedinPostDao().deleteById(Long.parseLong(key));
        } catch (NumberFormatException ignored) {
            // not one of ours
        }
    }

    private static void assign(LinkedinPostEntity e, String field, JsonElement v) {
        switch (field) {
            case "externalId": e.externalId = JsonFields.string(v); break;
            case "searchKeywords": e.searchKeywords = JsonFields.string(v); break;
            case "author": e.author = JsonFields.string(v); break;
            case "authorUrl": e.authorUrl = JsonFields.string(v); break;
            case "authorHeadline": e.authorHeadline = JsonFields.string(v); break;
            case "text": e.text = JsonFields.string(v); break;
            case "postUrl": e.postUrl = JsonFields.string(v); break;
            case "postedAtText": e.postedAtText = JsonFields.string(v); break;
            case "reactionsCount": e.reactionsCount = JsonFields.integer(v); break;
            case "commentsCount": e.commentsCount = JsonFields.integer(v); break;
            case "scrapedAt": e.scrapedAt = JsonFields.string(v); break;
            case "comments": e.commentsJson = JsonFields.isNull(v) ? null : v.toString(); break;
            default: break; // id (the key), deleted (handled above)
        }
    }
}
