package com.jobsearcher.android.db;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.jobsearcher.android.db.dao.FilterEntryDao;
import com.jobsearcher.android.db.dao.NoteDao;
import com.jobsearcher.android.db.dao.VacancyDao;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.NoteEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;

@Database(
    entities = {VacancyEntity.class, FilterEntryEntity.class, NoteEntity.class},
    version = 5,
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

    public abstract VacancyDao vacancyDao();
    public abstract FilterEntryDao filterEntryDao();
    public abstract NoteDao noteDao();

    public static AppDatabase get(Context context) {
        if (instance == null) {
            synchronized (AppDatabase.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(
                            context.getApplicationContext(),
                            AppDatabase.class,
                            "job_searcher.db")
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                        .build();
                }
            }
        }
        return instance;
    }
}
