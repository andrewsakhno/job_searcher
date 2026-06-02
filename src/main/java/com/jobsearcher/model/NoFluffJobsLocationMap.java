package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "nofluffjobs_location_map")
public class NoFluffJobsLocationMap {

    @Id
    @Column(name = "url_location", length = 200)
    private String urlLocation;

    @Column(name = "real_location", nullable = false, length = 200)
    private String realLocation;

    public NoFluffJobsLocationMap() {}

    public NoFluffJobsLocationMap(String urlLocation, String realLocation) {
        this.urlLocation = urlLocation;
        this.realLocation = realLocation;
    }

    public String getUrlLocation() { return urlLocation; }
    public void setUrlLocation(String urlLocation) { this.urlLocation = urlLocation; }
    public String getRealLocation() { return realLocation; }
    public void setRealLocation(String realLocation) { this.realLocation = realLocation; }
}
