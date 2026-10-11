package com.jobsearcher.android.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.dao.FacebookPostDao;
import com.jobsearcher.android.db.entity.FacebookPostEntity;

import java.util.Collections;
import java.util.Map;

/** Applies {@code "facebook_post"} records to the {@code facebook_posts} table. */
public class FacebookPostApplier implements EntityApplier {

    public static final String ENTITY = "facebook_post";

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
        FacebookPostDao dao = db.facebookPostDao();

        // Deleted/hidden posts are dropped locally, not stored.
        if (Boolean.TRUE.equals(JsonFields.bool(fields.get("deleted")))
                || Boolean.TRUE.equals(JsonFields.bool(fields.get("hidden")))) {
            dao.deleteById(id);
            return false;
        }

        FacebookPostEntity e = dao.findById(id);
        boolean isNew = false;
        if (e == null) {
            if (!full) return false;
            e = new FacebookPostEntity();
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
            db.facebookPostDao().deleteById(Long.parseLong(key));
        } catch (NumberFormatException ignored) {
            // not one of ours
        }
    }

    private static void assign(FacebookPostEntity e, String field, JsonElement v) {
        switch (field) {
            case "groupName": e.groupName = JsonFields.string(v); break;
            case "groupUrl": e.groupUrl = JsonFields.string(v); break;
            case "author": e.author = JsonFields.string(v); break;
            case "authorUrl": e.authorUrl = JsonFields.string(v); break;
            case "text": e.text = JsonFields.string(v); break;
            case "postUrl": e.postUrl = JsonFields.string(v); break;
            case "postedAtText": e.postedAtText = JsonFields.string(v); break;
            case "scrapedAt": e.scrapedAt = JsonFields.string(v); break;
            case "relevanceScore": e.relevanceScore = JsonFields.integer(v); break;
            case "useful": e.useful = Boolean.TRUE.equals(JsonFields.bool(v)); break;
            default: break; // id (the key), deleted/hidden (handled above)
        }
    }
}
