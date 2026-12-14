package com.knowledgebase.document;

import com.knowledgebase.auth.AccountPrincipal;
import com.knowledgebase.document.Documents.Draft;
import com.knowledgebase.document.Documents.Publication;
import com.knowledgebase.document.Documents.Published;
import com.knowledgebase.document.Documents.VersionDetail;
import com.knowledgebase.document.Documents.VersionSummary;
import com.knowledgebase.document.Documents.WritingActivity;
import com.knowledgebase.shared.ApiException;
import com.knowledgebase.shared.Page;
import com.knowledgebase.shared.ReadVisibility;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.UriUtils;

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {
    private final DocumentService documents;

    public DocumentController(DocumentService documents) {
        this.documents = documents;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Draft create(@Valid @RequestBody Create input) {
        return documents.create(input.directoryId(), input.title(), input.markdown() == null ? "" : input.markdown());
    }

    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Draft importFile(MultipartHttpServletRequest request, @RequestParam(required = false) UUID directoryId,
            @RequestParam(required = false) String title) throws IOException {
        List<MultipartFile> files = request.getFiles("file");
        if (request.getMultiFileMap().size() != 1 || files.size() != 1) {
            throw ApiException.invalid("file", "请上传一个 Markdown 文件。");
        }
        var content = MarkdownImport.read(files.getFirst(), title);
        return documents.create(directoryId, content.title(), content.markdown());
    }

    @GetMapping("/writing-activity")
    public WritingActivity writingActivity() {
        return documents.writingActivity();
    }

    @GetMapping("/{id}")
    public Published published(@PathVariable UUID id) {
        return documents.published(id);
    }

    @PatchMapping(path = "/{id}/visibility", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ReadVisibility updateVisibility(@PathVariable UUID id, @Valid @RequestBody ReadVisibility.Update input) {
        return documents.updateVisibility(id, input.visibleInRead());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        documents.delete(id);
    }

    @GetMapping("/{id}/draft")
    public Draft draft(@PathVariable UUID id) {
        return documents.draft(id);
    }

    @GetMapping("/{id}/export")
    public ResponseEntity<byte[]> export(@PathVariable UUID id) {
        var exported = documents.export(id);
        return markdownDownload(exported.title(), ".md", exported.markdown());
    }

    @PutMapping(path = "/{id}/draft", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Draft save(@PathVariable UUID id, @Valid @RequestBody Save input) {
        return documents.save(id, input.title(), input.markdown(), input.draftRevision());
    }

    @PostMapping(path = "/{id}/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Publication publish(@PathVariable UUID id, @Valid @RequestBody Publish input,
            @AuthenticationPrincipal AccountPrincipal principal) {
        return documents.publish(id, input.draftRevision(), input.changeNote(), principal.id());
    }

    @GetMapping("/{id}/versions")
    public Page<VersionSummary> versions(@PathVariable UUID id, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return documents.versions(id, new Page.Request(page, size));
    }

    @GetMapping("/{id}/versions/{versionNo}")
    public VersionDetail version(@PathVariable UUID id, @PathVariable int versionNo) {
        return documents.version(id, versionNo);
    }

    @GetMapping("/{id}/versions/{versionNo}/export")
    public ResponseEntity<byte[]> exportVersion(@PathVariable UUID id, @PathVariable int versionNo) {
        var snapshot = documents.version(id, versionNo);
        return markdownDownload(snapshot.title(), "-V" + snapshot.versionNo() + ".md", snapshot.markdown());
    }

    @PostMapping(path = "/{id}/versions/{versionNo}/restore", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Draft restore(@PathVariable UUID id, @PathVariable int versionNo, @Valid @RequestBody Restore input) {
        return documents.restore(id, versionNo, input.draftRevision());
    }

    private static ResponseEntity<byte[]> markdownDownload(String title, String suffix, String markdown) {
        String filename = title.replace('/', '_').replace('\\', '_') + suffix;
        String encoded = UriUtils.encode(filename, StandardCharsets.UTF_8);
        String disposition = "attachment; filename=\"document" + suffix + "\"; filename*=UTF-8''" + encoded;
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "markdown", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .body(markdown.getBytes(StandardCharsets.UTF_8));
    }

    public record Create(UUID directoryId, @NotNull String title, String markdown) {}
    public record Save(@NotNull String title, @NotNull String markdown, @NotNull @Positive Integer draftRevision) {}
    public record Publish(@NotNull @Positive Integer draftRevision, String changeNote) {}
    public record Restore(@NotNull @Positive Integer draftRevision) {}
}
