package com.jobsearcher.scraper;

/**
 * Identity of a job board built on the WordPress "WP Job Manager" plugin.
 *
 * @param name              display name, also stored as {@code JobPosting.source}
 * @param idPrefix          prefix of the generated {@code JobPosting.jobId}
 * @param defaultListingUrl {@code /jm-ajax/get_listings/} URL (with filter query) used when no urls are configured
 */
public record WpJobManagerSite(String name, String idPrefix, String defaultListingUrl) {}
