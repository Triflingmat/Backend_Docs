package com.knowledgebase.directory;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.knowledgebase.shared.ApiException;
import com.knowledgebase.shared.ReadVisibility;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class DirectoryController {
    private final DirectoryService directories;

    public DirectoryController(DirectoryService directories) {
        this.directories = directories;
    }

    @GetMapping("/tree")
    public DirectoryService.Tree tree(@RequestParam(defaultValue = "read") String view) {
        return directories.tree(switch (view) {
            case "read" -> false;
            case "manage" -> true;
            default -> throw ApiException.invalid("view", "视图须为 read 或 manage。");
        });
    }

    @PostMapping(path = "/directories", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DirectoryRepository.Directory create(@RequestBody CreateDirectory input) {
        return directories.create(input.parentId(), input.name());
    }

    @PatchMapping(path = "/directories/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public DirectoryRepository.Directory rename(@PathVariable UUID id, @RequestBody RenameDirectory input) {
        return directories.rename(id, input.name());
    }

    @PatchMapping(path = "/directories/{id}/location", consumes = MediaType.APPLICATION_JSON_VALUE)
    public DirectoryRepository.Directory move(@PathVariable UUID id, @RequestBody MoveDirectory input) {
        return directories.move(id, input.parentId(), input.name());
    }

    @PatchMapping(path = "/directories/{id}/visibility", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ReadVisibility updateVisibility(@PathVariable UUID id, @Valid @RequestBody ReadVisibility.Update input) {
        return directories.updateVisibility(id, input.visibleInRead());
    }

    @DeleteMapping("/directories/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        directories.delete(id);
    }

    public record CreateDirectory(UUID parentId, String name) {}
    public record RenameDirectory(String name) {}
    public record MoveDirectory(@JsonProperty(required = true) UUID parentId, String name) {}
}
