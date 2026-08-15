package com.jobsearcher.android.db;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.jobsearcher.android.db.dao.EmailMatchDao;
import com.jobsearcher.android.db.dao.FilterEntryDao;
import com.jobsearcher.android.db.dao.KnowledgeBankEntryDao;
import com.jobsearcher.android.db.dao.LinkedinNotificationDao;
import com.jobsearcher.android.db.dao.NoteDao;
import com.jobsearcher.android.db.dao.PendingKbInterviewDao;
import com.jobsearcher.android.db.dao.VacancyDao;
import com.jobsearcher.android.db.entity.EmailMatchEntity;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.KnowledgeBankEntryEntity;
import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;
import com.jobsearcher.android.db.entity.NoteEntity;
import com.jobsearcher.android.db.entity.PendingKbInterviewEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;

@Database(
    entities = {VacancyEntity.class, FilterEntryEntity.class, NoteEntity.class, EmailMatchEntity.class, KnowledgeBankEntryEntity.class, PendingKbInterviewEntity.class, LinkedinNotificationEntity.class},
    version = 14,
    exportSchema = false
)
public abstract class AppDatabase extends RoomDatabase {

    private static volatile AppDatabase instance;

    static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN cv_match_score INTEGER");
            db.execSQL("ALTER TABLE vacancies ADD COLUMN cv_match_matches TEXT");
            db.execSQL("ALTER TABLE vacancies ADD COLUMN cv_match_differences TEXT");
        }
    };

    static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN cv_match_computed_at TEXT");
        }
    };

    static final Migration MIGRATION_3_4 = new Migration(3, 4) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN marked INTEGER");
            db.execSQL("ALTER TABLE vacancies ADD COLUMN marked_at TEXT");
            db.execSQL("ALTER TABLE vacancies ADD COLUMN pending_marked_at TEXT");
        }
    };

    static final Migration MIGRATION_4_5 = new Migration(4, 5) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN has_generated_cv INTEGER");
        }
    };

    static final Migration MIGRATION_5_6 = new Migration(5, 6) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN pdf_bytes BLOB");
        }
    };

    static final Migration MIGRATION_6_7 = new Migration(6, 7) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS email_matches ("
                + "id INTEGER PRIMARY KEY NOT NULL, "
                + "job_id TEXT, "
                + "gmail_message_id TEXT, "
                + "sender_email TEXT, "
                + "sender_domain TEXT, "
                + "subject TEXT, "
                + "snippet TEXT, "
                + "classification TEXT, "
                + "classification_reason TEXT, "
                + "received_at TEXT)");
        }
    };

    static final Migration MIGRATION_7_8 = new Migration(7, 8) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS knowledge_bank_entries ("
                + "id INTEGER PRIMARY KEY NOT NULL, "
                + "project TEXT, "
                + "skill TEXT, "
                + "description TEXT, "
                + "job_id TEXT, "
                + "vacancy_text TEXT, "
                + "dialogue_transcript TEXT, "
                + "status TEXT, "
                + "ai_assistant_result TEXT, "
                + "pending_resolution INTEGER NOT NULL DEFAULT 0)");
        }
    };

    static final Migration MIGRATION_8_9 = new Migration(8, 9) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS pending_kb_interviews ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                + "job_id TEXT, "
                + "skill TEXT, "
                + "project TEXT, "
                + "description TEXT)");
        }
    };

    static final Migration MIGRATION_9_10 = new Migration(9, 10) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS linkedin_ready_drafts ("
                + "id INTEGER PRIMARY KEY NOT NULL, "
                + "thread_id TEXT, "
                + "thread_url TEXT, "
                + "contact_name TEXT, "
                + "folder TEXT, "
                + "reply_text TEXT, "
                + "confident INTEGER NOT NULL DEFAULT 0, "
                + "inserted_at TEXT, "
                + "approved_for_send INTEGER NOT NULL DEFAULT 0)");
        }
    };

    static final Migration MIGRATION_10_11 = new Migration(10, 11) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS linkedin_notifications ("
                + "id INTEGER PRIMARY KEY NOT NULL, "
                + "thread_id TEXT, "
                + "thread_url TEXT, "
                + "contact_name TEXT, "
                + "folder TEXT, "
                + "reply_text TEXT, "
                + "confident INTEGER NOT NULL DEFAULT 0, "
                + "inserted_at TEXT, "
                + "approved_for_send INTEGER NOT NULL DEFAULT 0, "
                + "sent INTEGER NOT NULL DEFAULT 0, "
                + "sent_at TEXT)");
        }
    };

    static final Migration MIGRATION_11_12 = new Migration(11, 12) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN sub_source TEXT");
        }
    };

    /** Merges the old drawer "Notification" tab into the bottom-nav "LinkedIn Notifications" tab (linkedin_notifications), so the now-unused linkedin_ready_drafts mirror table is dropped. */
    static final Migration MIGRATION_12_13 = new Migration(12, 13) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE linkedin_notifications ADD COLUMN pending_dismiss INTEGER NOT NULL DEFAULT 0");
            db.execSQL("DROP TABLE IF EXISTS linkedin_ready_drafts");
        }
    };

    /** Question rows (needsAnswer) surfaced from the Auto-Check ("unattended") pipeline for a low-confidence result — see {@code LinkedinNotificationAdapter}'s third row shape. */
    static final Migration MIGRATION_13_14 = new Migration(13, 14) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE linkedin_notifications ADD COLUMN needsAnswer INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE linkedin_notifications ADD COLUMN interpretation TEXT");
        }
    };

    public abstract VacancyDao vacancyDao();
    public abstract FilterEntryDao filterEntryDao();
    public abstract NoteDao noteDao();
    public abstract EmailMatchDao emailMatchDao();
    public abstract KnowledgeBankEntryDao knowledgeBankEntryDao();
    public abstract PendingKbInterviewDao pendingKbInterviewDao();
    public abstract LinkedinNotificationDao linkedinNotificationDao();

    public static AppDatabase get(Context context) {
        if (instance == null) {
            synchronized (AppDatabase.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(
                            context.getApplicationContext(),
                            AppDatabase.class,
                            "job_searcher.db")
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
                        .build();
                }
            }
        }
        return instance;
    }
}
