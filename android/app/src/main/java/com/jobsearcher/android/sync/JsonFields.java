package com.jobsearcher.android.sync;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.List;

/** Null-safe readers for wire values, shared by the entity appliers. */
final class JsonFields {

    private JsonFields() {}

    static boolean isNull(JsonElement e) {
        return e == null || e.isJsonNull();
    }

    static String string(JsonElement e) {
        return isNull(e) ? null : e.getAsString();
    }

    static Integer integer(JsonElement e) {
        return isNull(e) ? null : e.getAsInt();
    }

    static Long longValue(JsonElement e) {
        return isNull(e) ? null : e.getAsLong();
    }

    static Boolean bool(JsonElement e) {
        return isNull(e) ? null : e.getAsBoolean();
    }

    /** A JSON array of strings joined with {@code separator}; null stays null. */
    static String joined(JsonElement e, String separator) {
        if (isNull(e) || !e.isJsonArray()) return null;
        JsonArray array = e.getAsJsonArray();
        List<String> parts = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (!isNull(item)) parts.add(item.getAsString());
        }
        return String.join(separator, parts);
    }
}
