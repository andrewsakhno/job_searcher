package com.jobsearcher.android.util;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/** Wraps a Context with a Configuration pinned to the given language, so its resources
 *  (and any Context derived from it — Fragments/Adapters via requireContext()/getContext())
 *  resolve against that locale regardless of the device's system language. */
public final class LocaleHelper {

    private LocaleHelper() {}

    public static Context wrap(Context context, String language) {
        Locale locale = new Locale(language);
        Locale.setDefault(locale);
        Configuration config = new Configuration(context.getResources().getConfiguration());
        config.setLocale(locale);
        return context.createConfigurationContext(config);
    }
}
