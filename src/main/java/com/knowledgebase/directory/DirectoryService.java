package com.knowledgebase.directory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.knowledgebase.document.DocumentRepository;
import com.knowledgebase.document.Documents.Status;
import com.knowledgebase.shared.ApiException;
import com.knowledgebase.shared.ApiText;
import com.knowledgebase.shared.ReadVisibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DirectoryService {
    private final DirectoryRepository directories;
    private final DocumentRepository documents;

    public DirectoryService(DirectoryRepository directories, DocumentRepository documents) {
        this.directories = directories;
        this.documents = documents;
    }

    public UUID requireDirectory(UUID externalId) {
        UUID id = DirectoryRepository.storedId(externalId);
        if ((externalId != null && DirectoryRepository.externalId(id) == null) || !directories.lockParent(id)) {
            throw missingDirectory();
        }
        return id;
    }

    @Transactional
    public DirectoryRepository.Directory create(UUID parentId, String name) {
        String normalized = ApiText.directoryName(name);
        UUID storedParent = requireDirectory(parentId);
        UUID id = UUID.randomUUID();
        if (!directories.insert(id, storedParent, normalized, ApiText.directoryKey(normalized))) {
            throw nameConflict();
        }
        return new DirectoryRepository.Directory(id, parentId, normalized, true);
    }

    @Transactional
    public DirectoryRepository.Directory rename(UUID id, String name) {
        var current = lockBusinessDirectory(id);
        String normalized = ApiText.directoryName(name);
        if (!current.name().equals(normalized) && !directories.rename(id, normalized, ApiText.directoryKey(normalized))) {
            throw nameConflict();
        }
        return new DirectoryRepository.Directory(id, DirectoryRepository.externalId(current.parentId()),
                normalized, current.visibleInRead());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DirectoryRepository.Directory move(UUID id, UUID parentId, String name) {
        requireBusinessId(id);
        String normalized = ApiText.directoryName(name);
        UUID root = DirectoryRepository.storedId(null);
        // Serialize moves before reading the ancestry so competing moves cannot both pass the cycle check.
        directories.lock(root).orElseThrow();
        UUID parent = DirectoryRepository.storedId(parentId);
        if (parentId != null && (root.equals(parent) || !directories.lockParent(parent))) {
            throw new ApiException(404, "PARENT_DIRECTORY_NOT_FOUND", "目标父目录不存在。");
        }
        var current = lockBusinessDirectory(id);
        boolean parentChanged = !parent.equals(current.parentId());
        if (parentChanged && directories.hasAncestor(parent, id)) {
            throw new ApiException(409, "DIRECTORY_MOVE_CYCLE", "不能将目录移动到自身或下级目录。");
        }
        if ((parentChanged || !normalized.equals(current.name()))
                && !directories.move(id, parent, normalized, ApiText.directoryKey(normalized))) {
            throw nameConflict();
        }
        return new DirectoryRepository.Directory(id, parentId, normalized, current.visibleInRead());
    }

    @Transactional
    public ReadVisibility updateVisibility(UUID id, boolean visible) {
        var current = lockBusinessDirectory(id);
        if (current.visibleInRead() != visible) {
            directories.updateVisibility(id, visible);
        }
        return new ReadVisibility(id, visible);
    }

    @Transactional
    public void delete(UUID id) {
        lockBusinessDirectory(id);
        if (!directories.deleteIfEmpty(id)) {
            throw new ApiException(409, "DIRECTORY_NOT_EMPTY", "请先清空目录中的子目录和文档。");
        }
    }

    private DirectoryRepository.Directory lockBusinessDirectory(UUID id) {
        requireBusinessId(id);
        return directories.lock(id).orElseThrow(DirectoryService::missingDirectory);
    }

    private static void requireBusinessId(UUID id) {
        if (DirectoryRepository.externalId(id) == null) {
            throw ApiException.invalid("id", "不能修改或删除系统根目录。");
        }
    }

    private static ApiException missingDirectory() {
        return new ApiException(404, "DIRECTORY_NOT_FOUND", "目录不存在。");
    }

    private static ApiException nameConflict() {
        return new ApiException(409, "DIRECTORY_NAME_CONFLICT", "同级目录中已有该名称。");
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Tree tree(boolean management) {
        UUID root = DirectoryRepository.storedId(null);
        Map<UUID, List<DirectoryNode>> subdirectories = new HashMap<>();
        Map<UUID, List<TreeNode>> contents = new HashMap<>();
        for (var directory : directories.list()) {
            var node = new DirectoryNode(directory.id(), directory.name(), new ArrayList<>(),
                    management ? directory.visibleInRead() : null);
            subdirectories.computeIfAbsent(directory.parentId(), ignored -> new ArrayList<>()).add(node);
            contents.put(node.id(), node.children());
        }
        contents.put(root, new ArrayList<>());
        var parents = new ArrayDeque<UUID>();
        var bottomUp = new ArrayDeque<UUID>();
        parents.add(root);
        while (!parents.isEmpty()) {
            UUID id = parents.removeFirst();
            bottomUp.addFirst(id);
            for (DirectoryNode node : subdirectories.getOrDefault(id, List.of())) {
                parents.addLast(node.id());
                contents.get(id).add(node);
            }
        }
        for (var document : documents.treeDocuments(management)) {
            contents.get(document.directoryId()).add(new DocumentNode(document.id(), document.title(), document.status(),
                    document.visibleInRead()));
        }
        if (!management) {
            for (UUID id : bottomUp) {
                contents.get(id).removeIf(node -> node instanceof DirectoryNode child && child.children().isEmpty());
            }
        }
        return new Tree(contents.get(root));
    }

    public record Tree(List<TreeNode> items) {}
    public sealed interface TreeNode permits DirectoryNode, DocumentNode {}

    public record DirectoryNode(UUID id, String name, List<TreeNode> children,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Boolean visibleInRead) implements TreeNode {
        @JsonProperty public String type() { return "DIRECTORY"; }
    }

    public record DocumentNode(UUID id, String title, @JsonInclude(JsonInclude.Include.NON_NULL) Status status,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Boolean visibleInRead) implements TreeNode {
        @JsonProperty public String type() { return "DOCUMENT"; }
    }
}
