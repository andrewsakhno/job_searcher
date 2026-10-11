package com.jobsearcher.android.network.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What the device holds for one entity — see the webapp's {@code ReconcileDto}. */
public class ReconcileDto {
    public String entity;
    /** Keys held with complete data. */
    public List<String> haveKeys = new ArrayList<>();
    /** Keys held but known to be incomplete (e.g. vacancies stored before the numeric id existed). */
    public List<String> staleKeys = new ArrayList<>();
    public Map<String, String> params = new HashMap<>();
}
