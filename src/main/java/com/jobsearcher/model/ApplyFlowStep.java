package com.jobsearcher.model;

/**
 * One recorded action in an {@link ApplyFlow} — the Selenium-style step list an {@link
 * ApplyFlowRepository} row's {@code stepsJson} deserializes into. Not a JPA entity: a plain,
 * Jackson-serializable value held as a list inside the flow's own JSON column, since a step never
 * needs to be queried on its own.
 *
 * <p>{@code selectorPrimary} is an XPath computed on the live page at recording time (see
 * {@code content.js#computeXPath}) — resolved fresh against whatever page a replay lands on, not
 * re-derived by a model. {@code dataKey} lets a step's value be resolved per-vacancy at replay time
 * from the same {@code ExtensionDataService} blocks the rest of the extension already uses (e.g.
 * {@code "cv.pdf"}, {@code "cover_letter"}, a vacancy field, or a markup); {@code staticValue} is used
 * instead when the step's value never varies by vacancy (a checkbox, a fixed dropdown choice). Exactly
 * one of the two is expected to be set for a {@code TYPE}/{@code SELECT}/{@code UPLOAD_FILE} step —
 * neither is set for a plain {@code CLICK}/{@code WAIT}.
 */
public class ApplyFlowStep {

    private ApplyFlowStepAction action;
    private String selectorPrimary;
    private String dataKey;
    private String staticValue;

    public ApplyFlowStep() {}

    public ApplyFlowStep(ApplyFlowStepAction action, String selectorPrimary, String dataKey, String staticValue) {
        this.action = action;
        this.selectorPrimary = selectorPrimary;
        this.dataKey = dataKey;
        this.staticValue = staticValue;
    }

    public ApplyFlowStepAction getAction() { return action; }
    public void setAction(ApplyFlowStepAction action) { this.action = action; }

    public String getSelectorPrimary() { return selectorPrimary; }
    public void setSelectorPrimary(String selectorPrimary) { this.selectorPrimary = selectorPrimary; }

    public String getDataKey() { return dataKey; }
    public void setDataKey(String dataKey) { this.dataKey = dataKey; }

    public String getStaticValue() { return staticValue; }
    public void setStaticValue(String staticValue) { this.staticValue = staticValue; }
}
