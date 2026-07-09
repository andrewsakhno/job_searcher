package com.jobsearcher.web.sync;

public class NoteDto {
    private Long webappId;
    private String androidId;
    private String text;
    private Integer width;
    private Integer height;
    private String createdAt;
    private String updatedAt;

    public NoteDto() {}

    public NoteDto(Long webappId, String androidId, String text, Integer width, Integer height,
                   String createdAt, String updatedAt) {
        this.webappId = webappId;
        this.androidId = androidId;
        this.text = text;
        this.width = width;
        this.height = height;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public Long getWebappId() { return webappId; }
    public void setWebappId(Long webappId) { this.webappId = webappId; }
    public String getAndroidId() { return androidId; }
    public void setAndroidId(String androidId) { this.androidId = androidId; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public Integer getWidth() { return width; }
    public void setWidth(Integer width) { this.width = width; }
    public Integer getHeight() { return height; }
    public void setHeight(Integer height) { this.height = height; }
    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }
    public String getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt; }
}
