package com.jobsearcher.scraper;

import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts human-readable "posted" labels into a date. Supports relative labels
 * ("Posted 5 days ago", "3 weeks ago", "an hour ago") and year-less month/day labels
 * ("October 20", Russian "20 октября") — the latter is resolved to the most recent past occurrence.
 */
final class PostedDateLabelParser {

    private static final Pattern RELATIVE = Pattern.compile(
            "(\\d+|an?)\\s+(minute|hour|day|week|month|year)s?\\s+ago", Pattern.CASE_INSENSITIVE);
    private static final Pattern MONTH_DAY = Pattern.compile(
            "([A-Za-z]+)\\s+(\\d{1,2})(?:,\\s*(\\d{4}))?");
    private static final Pattern DAY_MONTH = Pattern.compile(
            "(\\d{1,2})\\s+(\\p{L}+)(?:\\s+(\\d{4}))?");
    /** Russian month names in the genitive case ("20 октября"), indexed by month number - 1. */
    private static final List<String> RU_MONTHS_GENITIVE = List.of(
            "января", "февраля", "марта", "апреля", "мая", "июня",
            "июля", "августа", "сентября", "октября", "ноября", "декабря");
    private static final int DAYS_PER_WEEK = 7;
    private static final int ISO_DATE_LENGTH = 10;

    private PostedDateLabelParser() {}

    static Optional<LocalDate> parse(String label, LocalDate today) {
        if (label == null || label.isBlank()) return Optional.empty();

        Matcher rel = RELATIVE.matcher(label);
        if (rel.find()) {
            String qty = rel.group(1);
            long amount = Character.isDigit(qty.charAt(0)) ? Long.parseLong(qty) : 1;
            return Optional.of(switch (rel.group(2).toLowerCase(Locale.ROOT)) {
                case "minute", "hour" -> today;
                case "day" -> today.minusDays(amount);
                case "week" -> today.minusDays(amount * DAYS_PER_WEEK);
                case "month" -> today.minusMonths(amount);
                default -> today.minusYears(amount);
            });
        }

        Matcher md = MONTH_DAY.matcher(label.trim());
        if (md.find()) {
            Optional<LocalDate> date = toDate(monthOf(md.group(1)), md.group(2), md.group(3), today);
            if (date.isPresent()) return date;
        }

        Matcher dm = DAY_MONTH.matcher(label.trim());
        if (dm.find()) {
            return toDate(monthOf(dm.group(2)), dm.group(1), dm.group(3), today);
        }
        return Optional.empty();
    }

    /** Date part of an ISO-8601 timestamp ("2026-10-20T08:32:37Z", "2026-10-19T08:35:13.04"), zone ignored. */
    static Optional<LocalDate> parseIsoDate(String iso) {
        if (iso == null || iso.length() < ISO_DATE_LENGTH) return Optional.empty();
        try {
            return Optional.of(LocalDate.parse(iso.substring(0, ISO_DATE_LENGTH)));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** True when the date is known and strictly before the cutoff; a null cutoff disables the check. */
    static boolean isOlderThan(Optional<LocalDate> date, LocalDate cutoff) {
        return cutoff != null && date.isPresent() && date.get().isBefore(cutoff);
    }

    private static Optional<LocalDate> toDate(Optional<Month> month, String day, String year, LocalDate today) {
        if (month.isEmpty()) return Optional.empty();
        try {
            LocalDate date = LocalDate.of(
                    year != null ? Integer.parseInt(year) : today.getYear(), month.get(), Integer.parseInt(day));
            // Year-less label in the future can only mean last year's posting.
            return Optional.of(year == null && date.isAfter(today) ? date.minusYears(1) : date);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static Optional<Month> monthOf(String name) {
        int ruIndex = RU_MONTHS_GENITIVE.indexOf(name.toLowerCase(Locale.ROOT));
        if (ruIndex >= 0) return Optional.of(Month.of(ruIndex + 1));
        for (Month m : Month.values()) {
            if (m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).equalsIgnoreCase(name)
                    || m.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).equalsIgnoreCase(name)) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }
}
