package com.jobsearcher.android.db;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.jobsearcher.android.db.dao.EmailMatchDao;
import com.jobsearcher.android.db.dao.FacebookGroupFilterDao;
import com.jobsearcher.android.db.dao.FacebookPostDao;
import com.jobsearcher.android.db.dao.FilterEntryDao;
import com.jobsearcher.android.db.dao.KnowledgeBankEntryDao;
import com.jobsearcher.android.db.dao.LinkedinNotificationDao;
import com.jobsearcher.android.db.dao.LinkedinPostDao;
import com.jobsearcher.android.db.dao.NoteDao;
import com.jobsearcher.android.db.dao.PendingKbInterviewDao;
import com.jobsearcher.android.db.dao.SyncQueueDao;
import com.jobsearcher.android.db.dao.VacancyDao;
import com.jobsearcher.android.db.dao.VacancyPdfDao;
import com.jobsearcher.android.db.entity.EmailMatchEntity;
import com.jobsearcher.android.db.entity.FacebookGroupFilterEntity;
import com.jobsearcher.android.db.entity.FacebookPostEntity;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.KnowledgeBankEntryEntity;
import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;
import com.jobsearcher.android.db.entity.LinkedinPostEntity;
import com.jobsearcher.android.db.entity.InboxRecordEntity;
import com.jobsearcher.android.db.entity.NoteEntity;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;
import com.jobsearcher.android.db.entity.PendingKbInterviewEntity;
import com.jobsearcher.android.db.entity.ProcessedRecordEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.db.entity.VacancyPdfEntity;

@Database(
    entities = {VacancyEntity.class, FilterEntryEntity.class, NoteEntity.class, EmailMatchEntity.class, KnowledgeBankEntryEntity.class, PendingKbInterviewEntity.class, LinkedinNotificationEntity.class, FacebookPostEntity.class, VacancyPdfEntity.class, FacebookGroupFilterEntity.class, OutboxRecordEntity.class, InboxRecordEntity.class, ProcessedRecordEntity.class, LinkedinPostEntity.class},
    version = 31,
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

    /** Backs the bottom-nav "FB Groups" tab — mirrors {@code facebook_posts} from the webapp, see {@code SyncService#buildFacebookPosts}. */
    static final Migration MIGRATION_14_15 = new Migration(14, 15) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS facebook_posts ("
                + "id INTEGER PRIMARY KEY NOT NULL, "
                + "group_name TEXT, "
                + "group_url TEXT, "
                + "author TEXT, "
                + "author_url TEXT, "
                + "text TEXT, "
                + "post_url TEXT, "
                + "posted_at_text TEXT, "
                + "scraped_at TEXT)");
        }
    };

    /** Local-only translation cache for FB group posts — survives facebook_posts' deleteAll+insertAll since it lives in its own table. */
    static final Migration MIGRATION_15_16 = new Migration(15, 16) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS facebook_post_translations ("
                + "postId INTEGER PRIMARY KEY NOT NULL, "
                + "translated_text TEXT, "
                + "target_lang TEXT)");
        }
    };

    /** Adds the relevance score (0-100, mirrored from {@code FacebookPost#relevanceScore}) shown as a nested pill on the FB Groups tab and used by its min-score filter. */
    static final Migration MIGRATION_16_17 = new Migration(16, 17) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE facebook_posts ADD COLUMN relevance_score INTEGER");
        }
    };

    /** Mirrors the backend's {@code LinkedinReadyDraft#cancelled} — the candidate's "don't send this" marker, settable from here or the webapp's Recent-activity chat view (see {@code LinkedinNotificationAdapter#isActionable}). */
    static final Migration MIGRATION_17_18 = new Migration(17, 18) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE linkedin_notifications ADD COLUMN cancelled INTEGER NOT NULL DEFAULT 0");
        }
    };

    /** Backs the "FB Groups" tab's swipe-to-delete gesture — same locally-owned pending flag idiom as linkedin_notifications' pending_dismiss. */
    static final Migration MIGRATION_18_19 = new Migration(18, 19) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE facebook_posts ADD COLUMN pending_delete INTEGER NOT NULL DEFAULT 0");
        }
    };

    /** Backs the "FB Groups" pill's "Скрыть"/"Полезно" buttons — {@code pending_hidden} mirrors {@code pending_delete}'s idiom, {@code useful} mirrors the webapp-authoritative flag ({@code FacebookPost#isUseful()}). */
    static final Migration MIGRATION_19_20 = new Migration(19, 20) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE facebook_posts ADD COLUMN pending_hidden INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE facebook_posts ADD COLUMN pending_useful INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE facebook_posts ADD COLUMN useful INTEGER NOT NULL DEFAULT 0");
        }
    };

    /** Vector-match pill (VectorMatchService's free, LLM-generation-free % match) — structural sibling of the cv_match_* columns added by MIGRATION_1_2/2_3. */
    static final Migration MIGRATION_20_21 = new Migration(20, 21) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN cv_match_vector_score INTEGER");
            db.execSQL("ALTER TABLE vacancies ADD COLUMN cv_match_vector_missing_skills TEXT");
            db.execSQL("ALTER TABLE vacancies ADD COLUMN cv_match_vector_computed_at TEXT");
        }
    };

    /** Speeds up the Vacancies tab's hot paths (list sort, applied-company lookup, action filters) — see VacancyEntity's @Index annotations. */
    static final Migration MIGRATION_21_22 = new Migration(21, 22) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_discovered_at ON vacancies(discovered_at)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_applied_at ON vacancies(applied_at)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_dismissed ON vacancies(dismissed)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_company ON vacancies(company)");
        }
    };

    /**
     * Splits {@code pdf_bytes} out of {@code vacancies} into its own {@code vacancy_pdfs} table (see
     * VacancyPdfEntity's javadoc for why). SQLite's ALTER TABLE can't drop a column, so this
     * recreates {@code vacancies} without it, standard rename-swap style: copy any cached PDF bytes
     * out first (while the old table still has the column), rebuild the table minus the column,
     * copy every other column across, drop the old table, rename the new one into place, then
     * recreate the indices MIGRATION_21_22 added (they don't survive the table swap).
     */
    static final Migration MIGRATION_22_23 = new Migration(22, 23) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS vacancy_pdfs (" +
                "job_id TEXT NOT NULL, pdf_bytes BLOB, PRIMARY KEY(job_id))");
            db.execSQL("INSERT INTO vacancy_pdfs (job_id, pdf_bytes) " +
                "SELECT job_id, pdf_bytes FROM vacancies WHERE pdf_bytes IS NOT NULL");

            db.execSQL("CREATE TABLE vacancies_new (" +
                "job_id TEXT NOT NULL, title TEXT, company TEXT, locations TEXT, url TEXT, source TEXT, " +
                "sub_source TEXT, salary TEXT, skills TEXT, discovered_at TEXT, applied_at TEXT, " +
                "dismissed INTEGER, recruiter TEXT, last_modified_at TEXT, duplicate_of TEXT, " +
                "posted_at_label TEXT, pending_applied_at TEXT, pending_dismiss INTEGER, " +
                "pending_recruiter TEXT, cv_match_score INTEGER, cv_match_matches TEXT, " +
                "cv_match_differences TEXT, cv_match_computed_at TEXT, cv_match_vector_score INTEGER, " +
                "cv_match_vector_missing_skills TEXT, cv_match_vector_computed_at TEXT, marked INTEGER, " +
                "marked_at TEXT, pending_marked_at TEXT, has_generated_cv INTEGER, PRIMARY KEY(job_id))");
            db.execSQL("INSERT INTO vacancies_new (" +
                "job_id, title, company, locations, url, source, sub_source, salary, skills, " +
                "discovered_at, applied_at, dismissed, recruiter, last_modified_at, duplicate_of, " +
                "posted_at_label, pending_applied_at, pending_dismiss, pending_recruiter, " +
                "cv_match_score, cv_match_matches, cv_match_differences, cv_match_computed_at, " +
                "cv_match_vector_score, cv_match_vector_missing_skills, cv_match_vector_computed_at, " +
                "marked, marked_at, pending_marked_at, has_generated_cv) " +
                "SELECT job_id, title, company, locations, url, source, sub_source, salary, skills, " +
                "discovered_at, applied_at, dismissed, recruiter, last_modified_at, duplicate_of, " +
                "posted_at_label, pending_applied_at, pending_dismiss, pending_recruiter, " +
                "cv_match_score, cv_match_matches, cv_match_differences, cv_match_computed_at, " +
                "cv_match_vector_score, cv_match_vector_missing_skills, cv_match_vector_computed_at, " +
                "marked, marked_at, pending_marked_at, has_generated_cv FROM vacancies");

            db.execSQL("DROP TABLE vacancies");
            db.execSQL("ALTER TABLE vacancies_new RENAME TO vacancies");

            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_discovered_at ON vacancies(discovered_at)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_applied_at ON vacancies(applied_at)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_dismissed ON vacancies(dismissed)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_vacancies_company ON vacancies(company)");
        }
    };

    /** Backs the "no longer available on the webapp" soft-delete styling — see VacancyEntity#removedRemotely. */
    static final Migration MIGRATION_23_24 = new Migration(23, 24) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN removed_remotely INTEGER");
        }
    };

    /**
     * Local-only smart filters for the "FB Groups" tab (group name / person-in-group) — never
     * synced with the webapp, see {@link FacebookGroupFilterEntity}'s javadoc.
     */
    static final Migration MIGRATION_24_25 = new Migration(24, 25) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS facebook_group_filters ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                + "filter_type TEXT NOT NULL, "
                + "value TEXT NOT NULL, "
                + "group_context TEXT, "
                + "preferred INTEGER NOT NULL DEFAULT 0, "
                + "added_at TEXT)");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS "
                + "index_facebook_group_filters_filter_type_value_group_context "
                + "ON facebook_group_filters(filter_type, value, group_context)");
        }
    };

    /**
     * Drops facebook_post_translations: that on-device translation cache moved to its own db file
     * in the app's cache dir (see {@link TranslationCacheDatabase}) so the OS-level "Cache" storage
     * bucket can reclaim it — it was pure derived data (re-creatable via ML Kit) that had no
     * business sitting in "App data" forever.
     */
    static final Migration MIGRATION_25_26 = new Migration(25, 26) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("DROP TABLE IF EXISTS facebook_post_translations");
        }
    };

    /** "Recommended" vacancy flag (MCP-set, clear-only on the device) — see VacancyEntity#recommended. */
    static final Migration MIGRATION_26_27 = new Migration(26, 27) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN recommended INTEGER");
            db.execSQL("ALTER TABLE vacancies ADD COLUMN pending_recommended_clear INTEGER");
        }
    };

    /** Numeric webapp id shown on the vacancy pill — see VacancyEntity#serverId. */
    static final Migration MIGRATION_27_28 = new Migration(27, 28) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN server_id INTEGER");
        }
    };

    /** Outbox/inbox/processed-id tables for vacancies and Facebook posts — see com.jobsearcher.android.sync. */
    static final Migration MIGRATION_28_29 = new Migration(28, 29) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS sync_outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                + "uuid TEXT NOT NULL, entity TEXT, entity_key TEXT, kind TEXT, ts INTEGER NOT NULL, payload TEXT)");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sync_outbox_uuid ON sync_outbox (uuid)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_sync_outbox_entity_entity_key ON sync_outbox (entity, entity_key)");
            db.execSQL("CREATE TABLE IF NOT EXISTS sync_inbox (seq INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                + "uuid TEXT NOT NULL, entity TEXT, entity_key TEXT, kind TEXT, ts INTEGER NOT NULL, payload TEXT, "
                + "attempts INTEGER NOT NULL)");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sync_inbox_uuid ON sync_inbox (uuid)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_sync_inbox_entity_entity_key ON sync_inbox (entity, entity_key)");
            db.execSQL("CREATE TABLE IF NOT EXISTS sync_processed (uuid TEXT NOT NULL, processed_at INTEGER NOT NULL, PRIMARY KEY(uuid))");
        }
    };

    /** LinkedIn posts (with embedded comment tree) saved by an external model, synced as the "linkedin_post" entity. */
    static final Migration MIGRATION_29_30 = new Migration(29, 30) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS linkedin_posts ("
                + "id INTEGER PRIMARY KEY NOT NULL, "
                + "external_id TEXT, "
                + "search_keywords TEXT, "
                + "author TEXT, "
                + "author_url TEXT, "
                + "author_headline TEXT, "
                + "text TEXT, "
                + "post_url TEXT, "
                + "posted_at_text TEXT, "
                + "reactions_count INTEGER, "
                + "comments_count INTEGER, "
                + "scraped_at TEXT, "
                + "comments_json TEXT, "
                + "pending_delete INTEGER NOT NULL DEFAULT 0)");
        }
    };

    /** "Imported" vacancy flag (MCP-set, one-way from the webapp) — see VacancyEntity#imported. */
    static final Migration MIGRATION_30_31 = new Migration(30, 31) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE vacancies ADD COLUMN imported INTEGER");
        }
    };

    public abstract SyncQueueDao syncQueueDao();
    public abstract VacancyDao vacancyDao();
    public abstract VacancyPdfDao vacancyPdfDao();
    public abstract FilterEntryDao filterEntryDao();
    public abstract NoteDao noteDao();
    public abstract EmailMatchDao emailMatchDao();
    public abstract KnowledgeBankEntryDao knowledgeBankEntryDao();
    public abstract PendingKbInterviewDao pendingKbInterviewDao();
    public abstract LinkedinNotificationDao linkedinNotificationDao();
    public abstract FacebookPostDao facebookPostDao();
    public abstract FacebookGroupFilterDao facebookGroupFilterDao();
    public abstract LinkedinPostDao linkedinPostDao();

    public static AppDatabase get(Context context) {
        if (instance == null) {
            synchronized (AppDatabase.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(
                            context.getApplicationContext(),
                            AppDatabase.class,
                            "job_searcher.db")
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31)
                        .build();
                }
            }
        }
        return instance;
    }
}
