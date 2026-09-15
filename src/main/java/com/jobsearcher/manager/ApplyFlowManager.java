package com.jobsearcher.manager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.CollectionType;
import com.jobsearcher.model.ApplyFlow;
import com.jobsearcher.model.ApplyFlowStatus;
import com.jobsearcher.model.ApplyFlowStep;
import com.jobsearcher.model.ApplyFlowStepAction;
import com.jobsearcher.model.ApplyFlowVariant;
import com.jobsearcher.repository.ApplyFlowRepository;
import com.jobsearcher.repository.ApplyFlowVariantRepository;
import com.jobsearcher.service.ExtensionDataService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persists/replays {@link ApplyFlow} rows and tracks the in-progress recording session for whichever
 * tab an external model is currently driving via the {@code apply_flow_*} MCP tools ({@code
 * ExtensionMcpConfig}). A recording session lives only in memory ({@link #sessions}) — like {@code
 * ExtensionDebugCommandService}'s command queue, it only ever matters for the lifetime of one live
 * driving session, never needs to survive a server restart, and is deliberately not persisted until
 * {@link #finishRecording} succeeds.
 */
@Component
public class ApplyFlowManager {

    private final ApplyFlowRepository repository;
    private final ApplyFlowVariantRepository variantRepository;
    private final ObjectMapper objectMapper;
    private final ExtensionDataService extensionDataService;
    private final CollectionType stepListType;

    /** One entry per tab an MCP client has opened via apply_flow_open_vacancy, until that tab's session is discarded. */
    private final ConcurrentHashMap<Long, RecordingSession> sessions = new ConcurrentHashMap<>();

    public ApplyFlowManager(ApplyFlowRepository repository, ApplyFlowVariantRepository variantRepository,
                             ObjectMapper objectMapper, ExtensionDataService extensionDataService) {
        this.repository = repository;
        this.variantRepository = variantRepository;
        this.objectMapper = objectMapper;
        this.extensionDataService = extensionDataService;
        this.stepListType = objectMapper.getTypeFactory().constructCollectionType(List.class, ApplyFlowStep.class);
    }

    /**
     * A resolved flow to replay — either the platform's default {@link ApplyFlow} or one of its {@link
     * ApplyFlowVariant}s, whichever matches the page's landing domain (see {@link
     * #findByPlatformKeyAndDomain}). Callers that only ever need to read/replay a flow (not mutate the
     * underlying entity directly) work against this uniform shape instead of branching on which table it
     * came from.
     */
    public record ResolvedFlow(String platformKey, String domain, ApplyFlowStatus status, int version,
                                String stepsJson, Integer brokenStepIndex, boolean variant) {
        static ResolvedFlow of(ApplyFlow f) {
            return new ResolvedFlow(f.getPlatformKey(), f.getDomain(), f.getStatus(), f.getVersion(),
                    f.getStepsJson(), f.getBrokenStepIndex(), false);
        }

        static ResolvedFlow of(ApplyFlowVariant v) {
            return new ResolvedFlow(v.getPlatformKey(), v.getDomain(), v.getStatus(), v.getVersion(),
                    v.getStepsJson(), v.getBrokenStepIndex(), true);
        }
    }

    /** In-memory state for one tab currently open under external control — not an {@code @Entity}, never persisted directly. */
    public static class RecordingSession {
        public final Long tabId;
        public final String jobId;
        public final String platformKey;
        public final String domain;
        public volatile boolean recording;
        public final List<ApplyFlowStep> draftSteps;

        RecordingSession(Long tabId, String jobId, String platformKey, String domain, List<ApplyFlowStep> prefilled) {
            this.tabId = tabId;
            this.jobId = jobId;
            this.platformKey = platformKey;
            this.domain = domain;
            this.recording = false;
            this.draftSteps = new ArrayList<>(prefilled);
        }
    }

    @Transactional(readOnly = true)
    public Optional<ApplyFlow> findByPlatformKey(String platformKey) {
        return repository.findByPlatformKey(platformKey);
    }

    /**
     * Resolves the flow to replay for a platform's landing {@code domain} — an exact-domain {@link
     * ApplyFlowVariant} if one exists, else the platform's default {@link ApplyFlow}. This is the single
     * "which recorded sequence applies to this page" lookup both the replay engine and the MCP tools use
     * once multiple variants can exist for one platform.
     */
    @Transactional(readOnly = true)
    public Optional<ResolvedFlow> findByPlatformKeyAndDomain(String platformKey, String domain) {
        if (domain != null) {
            Optional<ApplyFlowVariant> variant = variantRepository.findByPlatformKeyAndDomain(platformKey, domain);
            if (variant.isPresent()) return variant.map(ResolvedFlow::of);
        }
        return repository.findByPlatformKey(platformKey).map(ResolvedFlow::of);
    }

    /** The platform's default flow plus every additional domain-keyed variant recorded for it — backs {@code apply_flow_list_variants}. */
    @Transactional(readOnly = true)
    public List<ApplyFlowVariant> listVariants(String platformKey) {
        return variantRepository.findByPlatformKeyOrderByLastUsedAtDesc(platformKey);
    }

    /**
     * True when the default flow or at least one variant for this platform is ACTIVE — the batch
     * runner's pre-dispatch eligibility check, which only knows the vacancy's *stored* URL (not the
     * true post-redirect landing domain a variant might be keyed on), so it can't yet know precisely
     * which flow will end up matching; it only needs to know whether anything is worth trying.
     */
    @Transactional(readOnly = true)
    public boolean hasAnyActive(String platformKey) {
        boolean defaultActive = repository.findByPlatformKey(platformKey)
                .map(f -> f.getStatus() == ApplyFlowStatus.ACTIVE).orElse(false);
        if (defaultActive) return true;
        return variantRepository.findByPlatformKeyOrderByLastUsedAtDesc(platformKey).stream()
                .anyMatch(v -> v.getStatus() == ApplyFlowStatus.ACTIVE);
    }

    @Transactional(readOnly = true)
    public List<ApplyFlow> findBroken() {
        return repository.findByStatusOrderByLastBrokenAtAsc(ApplyFlowStatus.BROKEN);
    }

    @Transactional(readOnly = true)
    public List<ApplyFlow> findNoFlow() {
        return repository.findByStatusOrderByLastBrokenAtAsc(ApplyFlowStatus.NO_FLOW);
    }

    /**
     * Platform keys with at least one ACTIVE default flow or variant — the vacancies table's "ready for
     * one-click auto-apply" badge. A platform counts as ready the moment any one of its recorded
     * sequences works, even if others (e.g. a different redirect-to-external-ATS variant) are still
     * broken — mirrors {@link #hasAnyActive}'s per-platform semantics, just batched across every platform
     * at once so the vacancies table doesn't need one query per row.
     */
    @Transactional(readOnly = true)
    public Set<String> activePlatformKeys() {
        Set<String> keys = new HashSet<>();
        for (ApplyFlow flow : repository.findByStatus(ApplyFlowStatus.ACTIVE)) {
            keys.add(flow.getPlatformKey());
        }
        for (ApplyFlowVariant variant : variantRepository.findByStatus(ApplyFlowStatus.ACTIVE)) {
            keys.add(variant.getPlatformKey());
        }
        return keys;
    }

    /**
     * Platform keys whose recorded flow(s) are BROKEN and not already covered by {@link
     * #activePlatformKeys()} (a platform with one broken variant and a working default flow, or vice
     * versa, is still "ready", not broken) — mapped to the step index to resume repair recording from.
     * Drives the vacancies table's "⚠️ Needs Repair" badge and its quick-repair action.
     */
    @Transactional(readOnly = true)
    public Map<String, Integer> brokenPlatformKeysWithStepIndex() {
        Set<String> active = activePlatformKeys();
        Map<String, Integer> result = new HashMap<>();
        for (ApplyFlow flow : repository.findByStatus(ApplyFlowStatus.BROKEN)) {
            if (!active.contains(flow.getPlatformKey())) {
                result.put(flow.getPlatformKey(), flow.getBrokenStepIndex());
            }
        }
        for (ApplyFlowVariant variant : variantRepository.findByStatus(ApplyFlowStatus.BROKEN)) {
            if (!active.contains(variant.getPlatformKey())) {
                result.putIfAbsent(variant.getPlatformKey(), variant.getBrokenStepIndex());
            }
        }
        return result;
    }

    public List<ApplyFlowStep> deserializeSteps(String stepsJson) {
        try {
            return objectMapper.readValue(stepsJson, stepListType);
        } catch (Exception e) {
            return List.of();
        }
    }

    private String serializeSteps(List<ApplyFlowStep> steps) {
        try {
            return objectMapper.writeValueAsString(steps);
        } catch (Exception e) {
            return "[]";
        }
    }

    /** Registers a freshly opened tab's session, without starting recording — {@link #startRecording} does that explicitly. */
    public void openSession(Long tabId, String jobId, String platformKey, String domain) {
        sessions.put(tabId, new RecordingSession(tabId, jobId, platformKey, domain, List.of()));
    }

    public RecordingSession getSession(Long tabId) {
        return sessions.get(tabId);
    }

    public void closeSession(Long tabId) {
        sessions.remove(tabId);
    }

    /**
     * Moves an in-progress recording session to a new tab id, keeping its draft steps and {@code
     * recording} flag intact. Needed because clicking "Apply" often opens the actual application form
     * in a brand-new tab (an {@code <a target="_blank">} or {@code window.open} to the ATS) rather than
     * navigating the same tab — without this, everything the human does after that click happens in a
     * tab the recorder was never armed on and is silently lost.
     */
    public void transferSession(Long oldTabId, Long newTabId) {
        RecordingSession session = sessions.remove(oldTabId);
        if (session == null) return;
        RecordingSession moved = new RecordingSession(newTabId, session.jobId, session.platformKey, session.domain, session.draftSteps);
        moved.recording = session.recording;
        sessions.put(newTabId, moved);
    }

    /**
     * Starts (or restarts) recording on an already-open session. {@code resumeFromStepIndex} is null
     * for a fresh recording; when set (a repair), the draft is prefilled with the existing persisted
     * flow's steps up to that index, so {@link #finishRecording} only needs to replace the broken tail
     * rather than re-recording the whole sequence from scratch.
     */
    public RecordingSession startRecording(Long tabId, Integer resumeFromStepIndex) {
        RecordingSession session = sessions.get(tabId);
        if (session == null) return null;
        List<ApplyFlowStep> prefilled = List.of();
        if (resumeFromStepIndex != null) {
            // Domain-aware: a repair on a variant's broken step must prefill from that variant's own
            // steps, not the platform's default flow — otherwise a repair on a redirect-to-external-ATS
            // variant would silently splice onto the wrong (default) sequence.
            prefilled = findByPlatformKeyAndDomain(session.platformKey, session.domain)
                    .map(flow -> deserializeSteps(flow.stepsJson()))
                    .map(steps -> steps.subList(0, Math.min(resumeFromStepIndex, steps.size())))
                    .orElse(List.of());
        }
        RecordingSession restarted = new RecordingSession(tabId, session.jobId, session.platformKey, session.domain, prefilled);
        restarted.recording = true;
        sessions.put(tabId, restarted);
        return restarted;
    }

    /** No-op (silently) if this tab isn't currently recording — a caller reading/probing between real steps shouldn't need to know or care. */
    public void appendStepIfRecording(Long tabId, ApplyFlowStep step) {
        RecordingSession session = sessions.get(tabId);
        if (session != null && session.recording) {
            session.draftSteps.add(step);
        }
    }

    /**
     * Appends one step observed by content.js's passive DOM recorder (a human filling out the real form
     * themselves) — the manual counterpart to {@code appendStepIfRecording}, which only ever receives
     * steps an external MCP-driving model already decided on. {@code recordedValue} is resolved against
     * this session's own vacancy's {@link ExtensionDataService.DataBlock}s (the same CV/cover-letter/
     * vacancy/Markup blocks the side panel already renders): an exact value match becomes {@code
     * dataKey} so replay re-resolves it per-vacancy, otherwise it's stored verbatim as {@code
     * staticValue}. A blank/null value (a plain click, or a file input, which never carries its file's
     * content here) leaves both unset — {@code UPLOAD_FILE} steps default to {@code dataKey: "cv.pdf"},
     * mirroring the one existing special case, {@code FlowRun#attachCvFileStep}.
     */
    public void appendRecordedStep(Long tabId, ApplyFlowStepAction action, String selectorPrimary, String recordedValue) {
        RecordingSession session = sessions.get(tabId);
        if (session == null || !session.recording) return;
        String dataKey = null;
        String staticValue = null;
        if (action == ApplyFlowStepAction.UPLOAD_FILE) {
            dataKey = "cv.pdf";
        } else if (recordedValue != null && !recordedValue.isBlank()) {
            String trimmed = recordedValue.trim();
            dataKey = extensionDataService.buildBlocks(session.jobId).stream()
                    .filter(block -> trimmed.equals(block.value() == null ? null : block.value().trim()))
                    .map(ExtensionDataService.DataBlock::key)
                    .findFirst()
                    .orElse(null);
            if (dataKey == null) {
                staticValue = recordedValue;
            }
        }
        session.draftSteps.add(new ApplyFlowStep(action, selectorPrimary, dataKey, staticValue));
    }

    /**
     * Persists the session's draft if {@code success} and at least one step was recorded; otherwise
     * discards the draft. Either way the session is removed — a finished recording has nothing left to
     * record.
     *
     * <p>{@code finalUrl} (the tab's URL at finish time, if known) decides where the draft lands: when
     * its host matches the domain recording started on ({@link RecordingSession#domain}), this upserts
     * the platform's default {@link ApplyFlow} exactly as before (splicing a repair's prefilled steps
     * with the human's new ones). When the host differs — e.g. the human ended up redirected to a
     * different ATS mid-recording — the platform's default flow is left untouched and the draft is
     * upserted into an {@link ApplyFlowVariant} keyed by that new domain instead, so a different variant
     * recorded earlier isn't silently overwritten. A null/unparsable {@code finalUrl} falls back to the
     * pre-existing default-flow-only behavior.
     */
    @Transactional
    public boolean finishRecording(Long tabId, boolean success, String finalUrl) {
        RecordingSession session = sessions.remove(tabId);
        if (session == null || !success || session.draftSteps.isEmpty()) return false;
        String finalDomain = hostOf(finalUrl);
        String stepsJson = serializeSteps(session.draftSteps);
        if (finalDomain != null && !finalDomain.equalsIgnoreCase(session.domain)) {
            ApplyFlowVariant variant = variantRepository.findByPlatformKeyAndDomain(session.platformKey, finalDomain).orElse(null);
            if (variant == null) {
                variant = new ApplyFlowVariant(session.platformKey, finalDomain, stepsJson);
            } else {
                variant.setStepsJson(stepsJson);
                variant.setVersion(variant.getVersion() + 1);
            }
            variant.setStatus(ApplyFlowStatus.ACTIVE);
            variant.setBrokenStepIndex(null);
            variantRepository.save(variant);
            return true;
        }
        ApplyFlow flow = repository.findByPlatformKey(session.platformKey).orElse(null);
        if (flow == null) {
            flow = new ApplyFlow(session.platformKey, session.domain, stepsJson);
        } else {
            flow.setDomain(finalDomain != null ? finalDomain : session.domain);
            flow.setStepsJson(stepsJson);
            flow.setVersion(flow.getVersion() + 1);
        }
        flow.setStatus(ApplyFlowStatus.ACTIVE);
        flow.setBrokenStepIndex(null);
        repository.save(flow);
        return true;
    }

    private static String hostOf(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            return java.net.URI.create(url).getHost();
        } catch (Exception e) {
            return null;
        }
    }

    @Transactional
    public void markBroken(String platformKey, String domain, int brokenStepIndex) {
        if (domain != null) {
            Optional<ApplyFlowVariant> variant = variantRepository.findByPlatformKeyAndDomain(platformKey, domain);
            if (variant.isPresent()) {
                ApplyFlowVariant v = variant.get();
                v.setStatus(ApplyFlowStatus.BROKEN);
                v.setBrokenStepIndex(brokenStepIndex);
                v.setLastBrokenAt(LocalDateTime.now());
                variantRepository.save(v);
                return;
            }
        }
        repository.findByPlatformKey(platformKey).ifPresent(flow -> {
            flow.setStatus(ApplyFlowStatus.BROKEN);
            flow.setBrokenStepIndex(brokenStepIndex);
            flow.setLastBrokenAt(LocalDateTime.now());
            repository.save(flow);
        });
    }

    /**
     * Marks a platform's flow NO_FLOW — used by the external model when it gives up auto-applying on a
     * marked vacancy (no flow was ever recorded, or an existing one is broken beyond a simple repair).
     * Upserts by {@code platformKey} like {@link #finishRecording}, since unlike {@link #markBroken}
     * there may be no existing row at all yet.
     */
    @Transactional
    public void markNoFlow(String platformKey, String domain) {
        ApplyFlow flow = repository.findByPlatformKey(platformKey).orElse(null);
        if (flow == null) {
            flow = new ApplyFlow(platformKey, domain, "[]");
        } else {
            flow.setDomain(domain);
        }
        flow.setStatus(ApplyFlowStatus.NO_FLOW);
        flow.setLastBrokenAt(LocalDateTime.now());
        repository.save(flow);
    }

    @Transactional
    public void touchUsed(String platformKey, String domain) {
        if (domain != null) {
            Optional<ApplyFlowVariant> variant = variantRepository.findByPlatformKeyAndDomain(platformKey, domain);
            if (variant.isPresent()) {
                ApplyFlowVariant v = variant.get();
                v.setLastUsedAt(LocalDateTime.now());
                variantRepository.save(v);
                return;
            }
        }
        repository.findByPlatformKey(platformKey).ifPresent(flow -> {
            flow.setLastUsedAt(LocalDateTime.now());
            repository.save(flow);
        });
    }
}
