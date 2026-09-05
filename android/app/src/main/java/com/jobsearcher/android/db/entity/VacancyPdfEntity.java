package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * Locally-cached bytes of a vacancy's tailored-CV PDF, split out of {@link VacancyEntity} into its
 * own table so a full-sync REPLACE upsert of the vacancies mirror (see SyncManager) can never touch
 * it — previously the PDF bytes lived as a column on {@code vacancies} and every sync had to
 * manually capture/restore them around the REPLACE upsert to avoid wiping them to NULL, and every
 * list/search query had to explicitly exclude the column to avoid loading a possibly large BLOB per
 * row. Row only exists once a CV has actually been downloaded; absent otherwise.
 */
@Entity(tableName = "vacancy_pdfs")
public class VacancyPdfEntity {

    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "job_id")
    public String jobId = "";

    @ColumnInfo(name = "pdf_bytes")
    public byte[] pdfBytes;
}
