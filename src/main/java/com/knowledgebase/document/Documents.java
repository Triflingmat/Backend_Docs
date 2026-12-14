package com.knowledgebase.document;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class Documents {
    private Documents() {}

    public enum Status {
        DRAFT_ONLY, PUBLISHED, PENDING_CHANGES;

        public static Status of(Integer version, boolean sameContent) {
            if (version == null) {
                return DRAFT_ONLY;
            }
            return sameContent ? PUBLISHED : PENDING_CHANGES;
        }
    }

    public record Draft(UUID id, UUID directoryId, String title, String markdown, int draftRevision,
                        Integer publishedVersionNo, Status status, Instant updatedAt) {}

    public record Published(UUID id, UUID directoryId, String title, String markdown, int versionNo,
                            Instant publishedAt) {}
    public record Export(String title, String markdown) {}

    public record VersionSummary(int versionNo, String title, Instant publishedAt, String publishedBy,
                                 String changeNote) {}

    public record VersionDetail(UUID id, UUID directoryId, String title, String markdown, int versionNo,
                                Instant publishedAt, String publishedBy, String changeNote) {
        public VersionSummary summary() {
            return new VersionSummary(versionNo, title, publishedAt, publishedBy, changeNote);
        }
    }

    public record Publication(int draftRevision, VersionSummary version, boolean created) {}
    public record WritingDay(LocalDate date, long documentCount) {}
    public record WritingActivity(LocalDate startDate, LocalDate endDate, String timeZone, long totalDocuments,
                                  int writingDays, int consecutiveDays, List<WritingDay> days) {}

    public record TreeDocument(UUID id, UUID directoryId, String title, Status status, Boolean visibleInRead) {}
}
