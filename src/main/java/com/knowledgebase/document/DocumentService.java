package com.knowledgebase.document;

import com.knowledgebase.directory.DirectoryService;
import com.knowledgebase.document.Documents.Draft;
import com.knowledgebase.document.Documents.Export;
import com.knowledgebase.document.Documents.Publication;
import com.knowledgebase.document.Documents.Published;
import com.knowledgebase.document.Documents.Status;
import com.knowledgebase.document.Documents.VersionDetail;
import com.knowledgebase.document.Documents.VersionSummary;
import com.knowledgebase.document.Documents.WritingActivity;
import com.knowledgebase.document.Documents.WritingDay;
import com.knowledgebase.search.SearchService;
import com.knowledgebase.shared.ApiException;
import com.knowledgebase.shared.ApiText;
import com.knowledgebase.shared.DatabaseValues;
import com.knowledgebase.shared.Page;
import com.knowledgebase.shared.ReadVisibility;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocumentService {
    private static final ZoneId WRITING_ZONE = ZoneId.of("Asia/Shanghai");
    private final DocumentRepository documents;
    private final DirectoryService directories;
    private final SearchService search;

    public DocumentService(DocumentRepository documents, DirectoryService directories, SearchService search) {
        this.documents = documents;
        this.directories = directories;
        this.search = search;
    }

    @Transactional
    public Draft create(UUID directoryId, String title, String markdown) {
        String cleanTitle = ApiText.title(title);
        String normalized = ApiText.markdown(markdown);
        UUID directory = directories.requireDirectory(directoryId);
        UUID id = UUID.randomUUID();
        documents.insert(id, directory, cleanTitle, normalized);
        return draft(id);
    }

    public WritingActivity writingActivity() {
        var endDate = LocalDate.now(WRITING_ZONE);
        var endExclusive = endDate.plusDays(1);
        var startDate = endExclusive.minusYears(1);
        var from = startDate.atStartOfDay(WRITING_ZONE);
        var until = endExclusive.atStartOfDay(WRITING_ZONE);
        var days = documents.writingDays(DatabaseValues.utcDateTime(from.toInstant()),
                DatabaseValues.utcDateTime(until.toInstant()), from.getOffset().getId());

        int consecutiveDays = 0;
        if (!days.isEmpty()) {
            LocalDate expected = days.getLast().date();
            for (WritingDay day : days.reversed()) {
                if (!day.date().equals(expected)) {
                    break;
                }
                consecutiveDays++;
                expected = expected.minusDays(1);
            }
        }
        return new WritingActivity(startDate, endDate, WRITING_ZONE.getId(),
                days.stream().mapToLong(WritingDay::documentCount).sum(), days.size(), consecutiveDays, days);
    }

    public Draft draft(UUID id) {
        return documents.draft(id).orElseThrow(DocumentService::missingDocument);
    }

    public Export export(UUID id) {
        return documents.export(id).orElseThrow(DocumentService::missingDocument);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Published published(UUID id) {
        return documents.published(id).orElseThrow(() -> {
            requireDocument(id);
            return new ApiException(404, "DOCUMENT_NOT_PUBLISHED", "文档当前不可阅读。");
        });
    }

    @Transactional
    public ReadVisibility updateVisibility(UUID id, boolean visible) {
        lockDocument(id);
        documents.updateVisibility(id, visible);
        return new ReadVisibility(id, visible);
    }

    @Transactional
    public void delete(UUID id) {
        lockDocument(id);
        documents.delete(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Draft save(UUID id, String title, String markdown, int revision) {
        String cleanTitle = ApiText.title(title);
        String normalized = ApiText.markdown(markdown);
        return replaceDraft(lockDraft(id, revision), cleanTitle, normalized);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Publication publish(UUID id, int revision, String changeNote, UUID accountId) {
        String note = ApiText.changeNote(changeNote);
        Draft draft = lockDraft(id, revision);
        if (draft.markdown().codePoints().allMatch(ApiText::isWhitespace)) {
            throw new ApiException(400, "EMPTY_DOCUMENT", "发布前须填写正文。");
        }
        if (draft.status() == Status.PUBLISHED) {
            return new Publication(draft.draftRevision(), version(id, draft.publishedVersionNo()).summary(), false);
        }
        int versionNo = draft.publishedVersionNo() == null ? 1 : Math.incrementExact(draft.publishedVersionNo());
        documents.insertVersion(draft, versionNo, accountId, note);
        VersionDetail version = version(id, versionNo);
        search.index(version);
        documents.setPublishedVersion(id, versionNo);
        return new Publication(Math.incrementExact(draft.draftRevision()), version.summary(), true);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<VersionSummary> versions(UUID id, Page.Request page) {
        requireDocument(id);
        return documents.versions(id, page);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public VersionDetail version(UUID id, int versionNo) {
        if (versionNo < 1) {
            throw ApiException.invalid("versionNo", "版本号须为正整数。");
        }
        return documents.version(id, versionNo).orElseThrow(() -> {
            requireDocument(id);
            return new ApiException(404, "VERSION_NOT_FOUND", "该文档没有此版本。");
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Draft restore(UUID id, int versionNo, int revision) {
        Draft draft = lockDraft(id, revision);
        VersionDetail snapshot = version(id, versionNo);
        return replaceDraft(draft, snapshot.title(), snapshot.markdown());
    }

    private Draft replaceDraft(Draft draft, String title, String markdown) {
        if (draft.title().equals(title) && draft.markdown().equals(markdown)) {
            return draft;
        }
        documents.updateDraft(draft.id(), title, markdown);
        return draft(draft.id());
    }

    private Draft lockDraft(UUID id, int revision) {
        lockDocument(id);
        // Reading after acquiring the row lock also sees any snapshot created by a prior publisher.
        Draft draft = draft(id);
        if (draft.draftRevision() != revision) {
            throw new ApiException(409, "DRAFT_CONFLICT", "草稿已被更新，请加载最新草稿后合并修改。",
                    Map.of("currentDraftRevision", draft.draftRevision()));
        }
        return draft;
    }

    private void lockDocument(UUID id) {
        if (!documents.lock(id)) {
            throw missingDocument();
        }
    }

    private void requireDocument(UUID id) {
        if (!documents.exists(id)) {
            throw missingDocument();
        }
    }

    private static ApiException missingDocument() {
        return new ApiException(404, "DOCUMENT_NOT_FOUND", "文档不存在。");
    }
}
