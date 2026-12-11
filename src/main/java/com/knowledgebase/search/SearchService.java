package com.knowledgebase.search;

import com.knowledgebase.directory.DirectoryRepository;
import com.knowledgebase.document.Documents.VersionDetail;
import com.knowledgebase.shared.ApiText;
import com.knowledgebase.shared.Page;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SearchService {
    private final SearchRepository search;
    private final DirectoryRepository directories;
    private final MarkdownText markdown;

    public SearchService(SearchRepository search, DirectoryRepository directories, MarkdownText markdown) {
        this.search = search;
        this.directories = directories;
        this.markdown = markdown;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void index(VersionDetail version) {
        search.upsert(version, markdown.extract(version.markdown()));
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public void rebuild() {
        search.clearForRebuild();
        UUID cursor = null;
        List<SearchRepository.Snapshot> batch;
        do {
            batch = search.currentSnapshots(cursor);
            for (var snapshot : batch) {
                search.upsert(snapshot, markdown.extract(snapshot.markdown()));
                cursor = snapshot.id();
            }
        } while (!batch.isEmpty());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<SearchHit> search(String query, Page.Request page) {
        String folded = ApiText.asciiFold(ApiText.query(query));
        var matches = search.find(folded, page);
        if (matches.items().isEmpty()) {
            return page.result(List.of(), matches.total());
        }
        Map<UUID, DirectoryRepository.Directory> tree = new HashMap<>();
        for (var directory : directories.list()) {
            tree.put(directory.id(), directory);
        }
        List<SearchHit> hits = matches.items().stream()
                .map(match -> new SearchHit(match.id(), match.title(), breadcrumb(match.directoryId(), tree),
                        snippet(match.bodyText(), folded), match.versionNo(), match.publishedAt())).toList();
        return page.result(hits, matches.total());
    }

    private static String snippet(String body, String foldedQuery) {
        int match = ApiText.asciiFold(body).indexOf(foldedQuery);
        int start = match < 0 ? 0 : body.offsetByCodePoints(match, -Math.min(50, body.codePointCount(0, match)));
        int end = body.offsetByCodePoints(start, Math.min(160, body.codePointCount(start, body.length())));
        return body.substring(start, end);
    }

    private static List<Breadcrumb> breadcrumb(UUID id, Map<UUID, DirectoryRepository.Directory> tree) {
        var path = new ArrayDeque<Breadcrumb>();
        while (DirectoryRepository.externalId(id) != null) {
            var directory = tree.get(id);
            path.addFirst(new Breadcrumb(id, directory.name()));
            id = directory.parentId();
        }
        return List.copyOf(path);
    }

    public record SearchHit(UUID id, String title, List<Breadcrumb> breadcrumb, String snippet,
                            int versionNo, Instant publishedAt) {}
    public record Breadcrumb(UUID id, String name) {}
}
