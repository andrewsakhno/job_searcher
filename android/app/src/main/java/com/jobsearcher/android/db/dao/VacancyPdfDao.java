package com.jobsearcher.android.db.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.VacancyPdfEntity;

@Dao
public interface VacancyPdfDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(VacancyPdfEntity entity);

    @Query("SELECT pdf_bytes FROM vacancy_pdfs WHERE job_id = :jobId")
    byte[] getPdfBytes(String jobId);

    @Query("DELETE FROM vacancy_pdfs")
    void deleteAll();

    /** Writes bytes for a jobId, upserting a row if one doesn't exist yet — used by both the download flow and the sync's cache-restore pass. */
    default void updatePdfBytes(String jobId, byte[] bytes) {
        VacancyPdfEntity entity = new VacancyPdfEntity();
        entity.jobId = jobId;
        entity.pdfBytes = bytes;
        upsert(entity);
    }
}
