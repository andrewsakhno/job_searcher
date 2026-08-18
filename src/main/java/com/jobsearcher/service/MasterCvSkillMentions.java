package com.jobsearcher.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rewrites mentions of a skill name in the Master CV text — shared by the Knowledge Bank "Combine"
 * bulk action ({@link KnowledgeBankCombineService}) and the single-entry skill rename
 * ({@code KnowledgeBankController#renameSkill}), which otherwise both need the exact same regex to
 * keep the {@code &skill} autocomplete mention and manual {@code **skill**} bold in sync with the
 * knowledge bank.
 */
public final class MasterCvSkillMentions {

    private MasterCvSkillMentions() {}

    // Mirrors the frontend's MASTER_CV_MARKUP_RE in profile.js — kept identical so what's highlighted
    // in the textarea is exactly what gets extracted as a candidate skill.
    private static final Pattern MENTION_RE = Pattern.compile("\\*\\*([^\\n*]+?)\\*\\*|&([^\\s&]+)");

    /** Replaces {@code &oldSkill} (the '&' autocomplete mention — bounded like its own trigger regex, i.e. up to whitespace/'&') and {@code **oldSkill**} (manual bold) with {@code newSkill}, case-insensitively. */
    public static String replace(String text, String oldSkill, String newSkill) {
        String quoted = Pattern.quote(oldSkill);
        String replacement = Matcher.quoteReplacement(newSkill);
        text = Pattern.compile("&" + quoted + "(?=[\\s&]|$)", Pattern.CASE_INSENSITIVE)
                .matcher(text).replaceAll("&" + replacement);
        text = Pattern.compile("\\*\\*" + quoted + "\\*\\*", Pattern.CASE_INSENSITIVE)
                .matcher(text).replaceAll("**" + replacement + "**");
        return text;
    }

    /** Distinct skill names mentioned via {@code **skill**} or {@code &skill} markup, in first-seen order. */
    public static List<String> extractSkills(String text) {
        List<String> result = new ArrayList<>();
        if (text == null) return result;
        Set<String> seen = new LinkedHashSet<>();
        Matcher matcher = MENTION_RE.matcher(text);
        while (matcher.find()) {
            String skill = (matcher.group(1) != null ? matcher.group(1) : matcher.group(2)).trim();
            if (!skill.isEmpty() && seen.add(skill.toLowerCase(Locale.ROOT))) {
                result.add(skill);
            }
        }
        return result;
    }
}
