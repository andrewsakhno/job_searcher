package com.jobsearcher.model;

/** Action kinds an {@link ApplyFlowStep} can replay — mirrors content.js's AGENT_EXECUTE_ACTION handler (executeAgentAction). */
public enum ApplyFlowStepAction {
    NAVIGATE,
    CLICK,
    TYPE,
    UPLOAD_FILE,
    WAIT
}
