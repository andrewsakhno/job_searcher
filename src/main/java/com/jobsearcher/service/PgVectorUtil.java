package com.jobsearcher.service;

import java.util.Locale;

/** Formats a raw embedding as the {@code '[v1,v2,...]'} literal pgvector's {@code ::vector} cast expects — shared by every hand-rolled pgvector table in this project (see {@link VacancyScoreCacheService}, {@link FacebookTopicTagEmbeddingService}). */
final class PgVectorUtil {

    private PgVectorUtil() {}

    static String toVectorLiteral(float[] embedding) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < embedding.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(Locale.ROOT, "%.8f", embedding[i]));
        }
        return sb.append(']').toString();
    }
}
