package com.jobsearcher.scraper;

import com.jobsearcher.model.JobPosting;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detail-page fallback for *.erecruiter.pl (e.g. skk.erecruiter.pl) — eRecruiter is a shared
 * Polish ATS: a single subdomain like "skk" hosts offer pages for many unrelated employers
 * (identified by comId in the URL), not one company's career site. There is no listing or
 * search page on these subdomains (root and every guessed listing path return 403/404), so
 * unlike the other scrapers here this one never discovers jobs on its own — {@link #fetchJobs()}
 * always returns empty. It only exists to be found via {@link #supportsUrl} by
 * {@code VacancyDescriptionRefresher} when some aggregator surfaces a job whose URL points to
 * an Offer.aspx page here, so its title/company/location/description can be scraped directly.
 *
 * Each employer can install a fully custom HTML/CSS skin for their offer page (own container
 * ids, own layout — confirmed by comparing two live templates), so the body markup is NOT a
 * reliable place to read title/company/location from. The one part of the page every skin
 * shares is the platform-generated {@code <meta name="description">} tag, always formatted as:
 *   "Praca w {company}: {title} | Oferta pracy w {location}. eRecruiter - Dbamy o Twoje rekrutacje"
 * That tag is parsed as the primary source of those three fields, with the default (unskinned)
 * template's own elements (#divWorkplace, .offComp, h1) as a fallback. The job description body
 * uses the default template's known containers (#divCompanyDescription, #divJobDescription,
 * #divRequirements, #divOpportunities) when present, falling back to the page's main content
 * wrapper (#offCont) with the RODO consent-clause boilerplate stripped out for custom skins.
 */
@Service
public class ErecruiterScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(ErecruiterScraperService.class);

    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Pattern META_DESCRIPTION_PATTERN = Pattern.compile(
            "Praca w (.+?): (.+?) \\| Oferta pracy w (.+)\\.\\s*eRecruiter",
            Pattern.DOTALL);

    private static final String[] DESCRIPTION_CONTAINER_IDS = {
            "divCompanyDescription", "divJobDescription", "divRequirements", "divOpportunities"
    };
    private static final String[] NOISE_SELECTORS = {
            "#divClause", "#Clause", "#Notes", "script", "style"
    };

    @Override
    public String getName() {
        return "eRecruiter";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public boolean supportsUrl(String url) {
        return url != null && url.contains("erecruiter.pl") && url.contains("Offer.aspx");
    }

    @Override
    public List<JobPosting> fetchJobs() {
        return List.of();
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .timeout(30_000)
                    .get();

            if (doc.selectFirst("#divNoOffer") != null) {
                log.warn("eRecruiter: fetchSingleJob {} — offer not found or expired: {}", jobId, url);
                return Optional.empty();
            }

            String[] fields = parseMetaFields(doc);
            String company  = fields[0];
            String title    = fields[1];
            String location = fields[2];

            if (title == null || title.isBlank()) {
                Element h1 = doc.selectFirst("h1");
                title = h1 != null ? h1.text().trim() : null;
            }
            if (company == null || company.isBlank()) {
                Element comp = doc.selectFirst(".offComp");
                company = comp != null ? comp.text().trim() : null;
            }
            if (location == null || location.isBlank()) {
                Element workplace = doc.selectFirst("#divWorkplace");
                location = workplace != null ? stripLabel(workplace) : null;
            }

            if (title == null || title.isBlank()) {
                log.warn("eRecruiter: fetchSingleJob {} — no title found: {}", jobId, url);
                return Optional.empty();
            }

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setTitle(title);
            job.setCompany(company);
            job.setLocations(LocationParser.parse(location));
            job.setUrl(url);
            job.setSource(getName());
            job.setDescription(buildDescription(doc));
            return Optional.of(job);
        } catch (Exception e) {
            log.warn("eRecruiter: fetchSingleJob {} — fetch failed: {}", jobId, e.getMessage());
            return Optional.empty();
        }
    }

    /** Returns {company, title, location}, any of which may be null if the tag is missing or doesn't match. */
    private String[] parseMetaFields(Document doc) {
        Element meta = doc.selectFirst("meta[name=description]");
        String content = meta != null ? meta.attr("content") : null;
        if (content == null || content.isBlank()) return new String[3];

        Matcher m = META_DESCRIPTION_PATTERN.matcher(content.trim());
        if (!m.find()) return new String[3];

        return new String[]{ m.group(1).trim(), m.group(2).trim(), m.group(3).trim() };
    }

    private String stripLabel(Element container) {
        Element label = container.selectFirst("span");
        String text = container.text().trim();
        if (label != null) {
            String labelText = label.text().trim();
            if (!labelText.isEmpty() && text.startsWith(labelText)) {
                text = text.substring(labelText.length()).trim();
            }
        }
        return text.isEmpty() ? null : text;
    }

    private String buildDescription(Document doc) {
        StringBuilder sb = new StringBuilder();
        for (String id : DESCRIPTION_CONTAINER_IDS) {
            Element el = doc.getElementById(id);
            if (el != null) sb.append(el.html()).append("\n");
        }
        if (sb.length() > 0) return sb.toString().trim();

        Element main = doc.selectFirst("#offCont");
        if (main == null) main = doc.body();
        if (main == null) return null;

        Element clone = main.clone();
        clone.select(String.join(",", NOISE_SELECTORS)).remove();
        String text = clone.html().trim();
        return text.isEmpty() ? null : text;
    }
}
