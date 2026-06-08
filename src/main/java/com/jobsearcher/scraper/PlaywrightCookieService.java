package com.jobsearcher.scraper;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Acquires session cookies interactively via a headed browser.
 *
 * Browser selection (tried in order):
 *  1. Installed Google Chrome  (channel "chrome")  — trusted by Google OAuth
 *  2. Installed Microsoft Edge (channel "msedge")  — also trusted by Google OAuth
 *  3. Playwright-bundled Chromium                  — may be blocked by Google OAuth
 *
 * Anti-detection flags applied to all variants:
 *  --disable-blink-features=AutomationControlled  (removes `navigator.webdriver` flag)
 *
 * Opens {@code loginUrl} in a visible browser window; the user completes login/CAPTCHA
 * manually. Once the current URL satisfies {@code loggedInPredicate}, all cookies are
 * captured and returned as a single {@code Cookie} header string ready for Jsoup.
 *
 * Bundled Chromium installation (one-time, only needed for fallback):
 *   mvn exec:java -e -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium"
 */
@Service
public class PlaywrightCookieService {

    private static final Logger log = LoggerFactory.getLogger(PlaywrightCookieService.class);
    private static final int LOGIN_TIMEOUT_MS = 300_000; // 5 minutes

    private static final List<String> CHANNEL_PREFERENCE = List.of("chrome", "msedge");
    private static final List<String> ANTI_DETECTION_ARGS =
            List.of("--disable-blink-features=AutomationControlled");

    /**
     * Opens a headed browser at {@code loginUrl}, waits for the user to log in,
     * then captures and returns all cookies as a semicolon-joined string.
     *
     * @param scraperName       label used in log messages
     * @param loginUrl          URL to navigate to (e.g. the site's login page)
     * @param loggedInPredicate returns {@code true} when the current URL indicates login success
     * @return cookie string (e.g. {@code "CTK=abc; JSESSIONID=xyz"}),
     *         or {@code null} if acquisition failed or timed out
     */
    public String acquireCookie(String scraperName, String loginUrl, Predicate<String> loggedInPredicate) {
        log.info("Playwright [{}]: opening browser at {} — please log in (timeout: 5 min)",
                scraperName, loginUrl);
        try (Playwright playwright = Playwright.create()) {
            Browser browser = launchBrowser(playwright);

            BrowserContext context = browser.newContext();
            Page page = context.newPage();

            // Suppress the navigator.webdriver property that sites use to detect automation
            page.addInitScript("Object.defineProperty(navigator, 'webdriver', {get: () => undefined})");

            page.navigate(loginUrl);

            // Block until the URL satisfies the "logged in" condition
            page.waitForURL(loggedInPredicate::test,
                    new Page.WaitForURLOptions().setTimeout(LOGIN_TIMEOUT_MS));

            // Brief pause to let post-login Set-Cookie headers propagate
            page.waitForTimeout(2_000);

            String cookieStr = context.cookies().stream()
                    .map(c -> c.name + "=" + c.value)
                    .collect(Collectors.joining("; "));
            int count = context.cookies().size();
            browser.close();

            if (cookieStr.isBlank()) {
                log.warn("Playwright [{}]: login succeeded but no cookies were captured", scraperName);
                return null;
            }
            log.info("Playwright [{}]: {} cookie(s) captured successfully", scraperName, count);
            return cookieStr;

        } catch (Exception e) {
            log.error("Playwright [{}]: acquisition failed — {}", scraperName, e.getMessage());
            return null;
        }
    }

    /**
     * Tries to launch Chrome, then Edge, then falls back to bundled Chromium.
     * All variants get the anti-detection args applied.
     */
    private Browser launchBrowser(Playwright playwright) {
        BrowserType chromium = playwright.chromium();
        for (String channel : CHANNEL_PREFERENCE) {
            try {
                Browser b = chromium.launch(new BrowserType.LaunchOptions()
                        .setHeadless(false)
                        .setChannel(channel)
                        .setArgs(ANTI_DETECTION_ARGS));
                log.info("Playwright: launched {} (channel: {})",
                        b.browserType().name(), channel);
                return b;
            } catch (Exception e) {
                log.debug("Playwright: channel '{}' not available — {}", channel, e.getMessage());
            }
        }
        log.warn("Playwright: Chrome/Edge not found — falling back to bundled Chromium " +
                 "(Google OAuth may block this; install Chrome for best results)");
        return chromium.launch(new BrowserType.LaunchOptions()
                .setHeadless(false)
                .setArgs(ANTI_DETECTION_ARGS));
    }
}
