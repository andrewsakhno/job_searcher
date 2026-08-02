package com.jobsearcher.service;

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
}
