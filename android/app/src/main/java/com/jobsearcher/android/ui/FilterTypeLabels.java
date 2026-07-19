package com.jobsearcher.android.ui;

import android.content.Context;

import com.jobsearcher.android.R;

/** Localized display label for a raw filter_entries.filter_type key ("companies", "locations", ...). */
public final class FilterTypeLabels {

    private FilterTypeLabels() {}

    public static String forType(Context ctx, String filterType) {
        if (filterType == null) return "";
        switch (filterType) {
            case "companies": return ctx.getString(R.string.filter_type_companies);
            case "locations": return ctx.getString(R.string.filter_type_locations);
            case "titles":    return ctx.getString(R.string.filter_type_titles);
            case "skills":    return ctx.getString(R.string.filter_type_skills);
            case "sources":   return ctx.getString(R.string.filter_type_sources);
            case "actions":   return ctx.getString(R.string.filter_type_actions);
            default:          return filterType;
        }
    }
}
