package com.jobsearcher.web.sync;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A device's description of what it holds for one entity, sent on a manual pull-to-refresh. The
 * server answers through the normal outbox: FULL records for visible keys the device lacks (or holds
 * only in {@code staleKeys}, i.e. without complete data) and DELETE records for keys the device
 * holds that the server no longer has.
 */
public class ReconcileDto {
    private String entity;
    private List<String> haveKeys = new ArrayList<>();
    private List<String> staleKeys = new ArrayList<>();
    private Map<String, String> params = new HashMap<>();

    public String getEntity() { return entity; }
    public void setEntity(String entity) { this.entity = entity; }
    public List<String> getHaveKeys() { return haveKeys; }
    public void setHaveKeys(List<String> haveKeys) { this.haveKeys = haveKeys != null ? haveKeys : new ArrayList<>(); }
    public List<String> getStaleKeys() { return staleKeys; }
    public void setStaleKeys(List<String> staleKeys) { this.staleKeys = staleKeys != null ? staleKeys : new ArrayList<>(); }
    public Map<String, String> getParams() { return params; }
    public void setParams(Map<String, String> params) { this.params = params != null ? params : new HashMap<>(); }
}
