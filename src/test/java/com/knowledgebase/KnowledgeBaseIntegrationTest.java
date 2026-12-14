package com.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgebase.auth.Accounts;
import com.knowledgebase.search.SearchService;
import com.knowledgebase.shared.DatabaseValues;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "KB_INITIAL_USERNAME=owner",
        "KB_INITIAL_PASSWORD=integration-test-password",
        "logging.structured.format.console="
})
@AutoConfigureMockMvc
class KnowledgeBaseIntegrationTest {
    private static final String API = "/api/v1";
    private static final String AUTH = API + "/auth";
    private static final String DOCS = API + "/documents";
    private static final String DIRECTORIES = API + "/directories";
    private static final IntegrationDatabase database = new IntegrationDatabase();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired SearchService search;
    @Autowired Accounts accounts;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws SQLException {
        database.configure(registry);
    }

    @AfterAll
    static void dropExternalTestDatabase() throws SQLException {
        database.close();
    }

    @Test
    void enforcesSessionAndCsrfLifecycle() throws Exception {
        mvc.perform(get(API + "/tree")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post(DOCS)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        Token anonymous = csrf(null);
        mvc.perform(anonymous.apply(post(AUTH + "/login").contentType(MediaType.APPLICATION_JSON)
                .content("{}"))).andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        mvc.perform(anonymous.apply(loginRequest("wrong"))).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        String previousSessionId = anonymous.session().getId();
        mvc.perform(anonymous.apply(loginRequest("integration-test-password"))).andExpect(status().isNoContent());
        assertThat(anonymous.session().getId()).isNotEqualTo(previousSessionId);
        mvc.perform(anonymous.apply(post(AUTH + "/logout"))).andExpect(status().isForbidden());
        Token authenticated = csrf(anonymous.session());
        mvc.perform(get(AUTH + "/me").session(authenticated.session()))
                .andExpect(jsonPath("$.username").value("owner"));
        mvc.perform(authenticated.apply(post(AUTH + "/logout"))).andExpect(status().isNoContent());
        assertThat(authenticated.session().isInvalid()).isTrue();
        mvc.perform(get(AUTH + "/me")).andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("SELECT password_hash FROM app_user").query(String.class).single())
                .startsWith("{bcrypt}").doesNotContain("integration-test-password");
    }

    @Test
    void importsMarkdownAndBuildsBothTrees() throws Exception {
        Token auth = login();
        String parent = field(mvc.perform(write(auth, post(API + "/directories"),
                Map.of("name", "  Éxamples  "))).andExpect(status().isCreated()).andReturn(), "id");
        mvc.perform(write(auth, post(API + "/directories"), Map.of("name", "E\u0301XAMPLES")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DIRECTORY_NAME_CONFLICT"));
        mvc.perform(write(auth, post(API + "/directories"), Map.of("name", "éxamples")))
                .andExpect(status().isCreated());
        String child = field(mvc.perform(write(auth, post(API + "/directories"),
                Map.of("parentId", parent, "name", "内层"))).andExpect(status().isCreated()).andReturn(), "id");
        var markdown = file("C:\\fakepath\\笔记.MD", "\uFEFF# 标题\r\n正文\r句子".getBytes(StandardCharsets.UTF_8));
        String id = field(mvc.perform(auth.apply(multipart(DOCS + "/import").file(markdown).param("directoryId", child)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.title").value("笔记"))
                .andExpect(jsonPath("$.markdown").value("# 标题\n正文\n句子"))
                .andExpect(jsonPath("$.status").value("DRAFT_ONLY"))
                .andExpect(jsonPath("$.publishedVersionNo").isEmpty()).andReturn(), "id");
        mvc.perform(get(DOCS + "/" + id).session(auth.session()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_PUBLISHED"));
        String export = DOCS + "/" + id + "/export";
        mvc.perform(get(export)).andExpect(status().isUnauthorized());
        mvc.perform(get(export).session(auth.session()))
                .andExpect(status().isOk()).andExpect(content().contentType("text/markdown;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"document.md\"; filename*=UTF-8''%E7%AC%94%E8%AE%B0.md"))
                .andExpect(content().bytes("# 标题\n正文\n句子".getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get(API + "/tree").session(auth.session()))
                .andExpect(jsonPath("$.items[?(@.id == '%s')]".formatted(parent)).isEmpty());
        mvc.perform(get(API + "/tree").param("view", "manage").session(auth.session()))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].children[0].children[0].status".formatted(parent))
                        .value("DRAFT_ONLY"));
        mvc.perform(write(auth, post(DOCS + "/" + id + "/publish"), Map.of("draftRevision", 1)))
                .andExpect(status().isOk());
        mvc.perform(get(API + "/tree").session(auth.session()))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].children[0].children[0].title".formatted(parent))
                        .value("笔记"));
        mvc.perform(get(API + "/search").param("q", "句子").session(auth.session()))
                .andExpect(jsonPath("$.items[0].breadcrumb[0].id").value(parent))
                .andExpect(jsonPath("$.items[0].breadcrumb[1].id").value(child));
        mvc.perform(get(export).session(auth.session())).andExpect(status().isOk())
                .andExpect(content().bytes("# 标题\n正文\n句子".getBytes(StandardCharsets.UTF_8)));
        mvc.perform(write(auth, patch(DOCS + "/" + id + "/visibility"), Map.of("visibleInRead", false)))
                .andExpect(status().isOk());
        mvc.perform(write(auth, put(DOCS + "/" + id + "/draft"), Map.of(
                "title", "新标题", "markdown", "未发布修改", "draftRevision", 2))).andExpect(status().isOk());
        mvc.perform(get(export).session(auth.session())).andExpect(status().isOk())
                .andExpect(content().bytes("未发布修改".getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get(DOCS + "/" + id + "/draft").session(auth.session()))
                .andExpect(jsonPath("$.draftRevision").value(3)).andExpect(jsonPath("$.publishedVersionNo").value(1));
        String empty = create(auth, "空文档", "");
        mvc.perform(get(DOCS + "/" + empty + "/export").session(auth.session()))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[0]));
        mvc.perform(get(DOCS + "/" + UUID.randomUUID() + "/export").session(auth.session()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
    }

    @Test
    void validatesImportAndRequestLimits() throws Exception {
        Token auth = login();
        mvc.perform(auth.apply(multipart(DOCS + "/import").file(file("a.txt", new byte[0]))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILE_EXTENSION"));
        mvc.perform(auth.apply(multipart(DOCS + "/import").file(file("a.md", new byte[]{(byte) 0xc0}))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILE_ENCODING"));
        mvc.perform(auth.apply(multipart(DOCS + "/import").file(file("a.md", new byte[512 * 1024 + 1]))))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        mvc.perform(auth.apply(multipart(DOCS + "/import").file(file("a.md", new byte[0])).file(file("b.md", new byte[0]))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details.fieldErrors[0].field").value("file"));
        mvc.perform(write(auth, post(DOCS), Map.of("title", "large", "markdown", "大".repeat(175_000))))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(auth.apply(post(DOCS).contentType(MediaType.APPLICATION_JSON)
                .content(" ".repeat(4 * 1024 * 1024 + 1)))).andExpect(status().isPayloadTooLarge());
        mvc.perform(auth.apply(post(DOCS).contentType(MediaType.TEXT_PLAIN).content("{}")))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        mvc.perform(get(API + "/search").param("q", "正文").param("size", "101").session(auth.session()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(get(DOCS + "/invalid-id").session(auth.session())).andExpect(status().isBadRequest());
        mvc.perform(get(DOCS + "/1-0-0-0-1").session(auth.session())).andExpect(status().isBadRequest());
        mvc.perform(write(auth, post(DOCS), Map.of("title", 123))).andExpect(status().isBadRequest());
        mvc.perform(write(auth, post(DOCS), Map.of("title", "Wrong ID", "directoryId", "1-0-0-0-1")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void keepsPublishedContentSeparateAndRestoresHistory() throws Exception {
        Token auth = login();
        String original = """
                橙色知识库 [表格链接](https://example.test/path)

                | 表头 |
                | --- |
                | Unicode表格 |

                ~~~
                getValue(%_)
                ~~~
                """;
        String id = create(auth, "Markdown first", original);
        String doc = DOCS + "/" + id;
        mvc.perform(get(doc + "/versions").session(auth.session())).andExpect(jsonPath("$.total").value(0));
        mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 1, "changeNote", " 示例 ")))
                .andExpect(jsonPath("$.version.versionNo").value(1))
                .andExpect(jsonPath("$.version.changeNote").value("示例"))
                .andExpect(jsonPath("$.version.publishedBy").value("owner"))
                .andExpect(jsonPath("$.draftRevision").value(2));
        mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 2)))
                .andExpect(jsonPath("$.created").value(false)).andExpect(jsonPath("$.draftRevision").value(2));
        for (String query : new String[]{"橙", "橙色知识库", "GETVALUE", "%", "_", "unicode表格", "表格链接"}) {
            mvc.perform(get(API + "/search").param("q", query).session(auth.session()))
                    .andExpect(jsonPath("$.items[0].id").value(id))
                    .andExpect(jsonPath("$.items[0].breadcrumb").isEmpty());
        }
        mvc.perform(write(auth, put(doc + "/draft"), Map.of("title", "Second", "markdown", "新正文甲", "draftRevision", 2)))
                .andExpect(jsonPath("$.status").value("PENDING_CHANGES")).andExpect(jsonPath("$.draftRevision").value(3));
        mvc.perform(write(auth, put(doc + "/draft"), Map.of("title", "Second", "markdown", "新正文甲", "draftRevision", 3)))
                .andExpect(jsonPath("$.draftRevision").value(3));
        mvc.perform(get(doc).session(auth.session())).andExpect(jsonPath("$.title").value("Markdown first"));
        mvc.perform(get(API + "/search").param("q", "GETVALUE").session(auth.session()))
                .andExpect(jsonPath("$.items[0].versionNo").value(1));
        mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 3)))
                .andExpect(jsonPath("$.version.versionNo").value(2));
        String historyExport = doc + "/versions/1/export";
        mvc.perform(get(historyExport)).andExpect(status().isUnauthorized());
        mvc.perform(write(auth, patch(doc + "/visibility"), Map.of("visibleInRead", false))).andExpect(status().isOk());
        mvc.perform(get(historyExport).session(auth.session())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"document-V1.md\"; filename*=UTF-8''Markdown%20first-V1.md"))
                .andExpect(content().contentType("text/markdown;charset=UTF-8"))
                .andExpect(content().bytes(original.getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get(doc + "/versions/0/export").session(auth.session())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(get(doc + "/versions/3/export").session(auth.session())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("VERSION_NOT_FOUND"));
        mvc.perform(get(doc + "/draft").session(auth.session())).andExpect(jsonPath("$.draftRevision").value(4))
                .andExpect(jsonPath("$.publishedVersionNo").value(2)).andExpect(jsonPath("$.markdown").value("新正文甲"));
        mvc.perform(write(auth, patch(doc + "/visibility"), Map.of("visibleInRead", true))).andExpect(status().isOk());
        mvc.perform(write(auth, post(doc + "/versions/1/restore"), Map.of("draftRevision", 4)))
                .andExpect(jsonPath("$.draftRevision").value(5)).andExpect(jsonPath("$.title").value("Markdown first"));
        mvc.perform(write(auth, post(doc + "/versions/1/restore"), Map.of("draftRevision", 5)))
                .andExpect(jsonPath("$.draftRevision").value(5));
        mvc.perform(get(API + "/search").param("q", "GETVALUE").session(auth.session()))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 5)))
                .andExpect(jsonPath("$.version.versionNo").value(3));
        search.rebuild();
        mvc.perform(get(API + "/search").param("q", "GETVALUE").session(auth.session()))
                .andExpect(jsonPath("$.items[0].versionNo").value(3));
        mvc.perform(get(doc + "/versions").param("size", "1").param("page", "2").session(auth.session()))
                .andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.items[0].versionNo").value(2));
        mvc.perform(get(doc + "/versions/1").session(auth.session()))
                .andExpect(jsonPath("$.title").value("Markdown first")).andExpect(jsonPath("$.changeNote").value("示例"));
    }

    @Test
    void onlyOneConcurrentPublisherCreatesAVersion() throws Exception {
        Token auth = login();
        String id = create(auth, "Concurrent", "并发内容");
        String doc = DOCS + "/" + id;
        var barrier = new CyclicBarrier(2);
        Callable<MvcResult> publish = () -> {
            barrier.await(10, TimeUnit.SECONDS);
            return mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 1))).andReturn();
        };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(publish);
            var second = executor.submit(publish);
            MvcResult[] results = {first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)};
            assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
            for (MvcResult result : results) {
                if (result.getResponse().getStatus() == 409) {
                    assertThat(body(result).path("code").asText()).isEqualTo("DRAFT_CONFLICT");
                    assertThat(body(result).path("details").path("currentDraftRevision").asInt()).isEqualTo(2);
                }
            }
        }
        mvc.perform(get(doc + "/versions").session(auth.session())).andExpect(jsonPath("$.total").value(1));
        assertThat(jdbc.sql("SELECT version_no FROM kb_document_publication WHERE document_id = :id")
                .param("id", id).query(Integer.class).list()).containsExactly(1);
    }

    @Test
    void preservesLargeUnicodeSnapshotsAndExactComparisonInMysql() throws Exception {
        Token auth = login();
        String term = "Needle📍865";
        String markdown = "🧭".repeat(70) + " " + term + " " + "尾".repeat(24_000);
        assertThat(markdown.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(64 * 1024);
        Instant before = Instant.now().minusSeconds(1);
        String id = create(auth, "Café Unique 865", markdown);
        String path = DOCS + "/" + id;
        MvcResult publication = mvc.perform(write(auth, post(path + "/publish"), Map.of("draftRevision", 1)))
                .andExpect(status().isOk()).andReturn();
        String publishedAt = body(publication).path("version").path("publishedAt").asText();
        assertThat(publishedAt).endsWith("Z");
        assertThat(Instant.parse(publishedAt)).isBetween(before, Instant.now().plusSeconds(1));
        assertThat(jdbc.sql("SELECT @@session.time_zone").query(String.class).single()).isEqualTo("+00:00");
        mvc.perform(get(path).session(auth.session())).andExpect(jsonPath("$.markdown").value(markdown))
                .andExpect(jsonPath("$.publishedAt").value(publishedAt));
        mvc.perform(get(path + "/versions/1").session(auth.session())).andExpect(jsonPath("$.markdown").value(markdown));

        MvcResult hit = mvc.perform(get(API + "/search").param("q", "needle📍865").session(auth.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(id))
                .andExpect(jsonPath("$.items[0].publishedAt").value(publishedAt)).andReturn();
        String snippet = body(hit).path("items").get(0).path("snippet").asText();
        assertThat(snippet).startsWith("🧭".repeat(49) + " " + term);
        assertThat(snippet.codePointCount(0, snippet.length())).isEqualTo(160);
        mvc.perform(get(API + "/search").param("q", "cafe unique 865").session(auth.session()))
                .andExpect(jsonPath("$.total").value(0));
        String bodyOnlyId = create(auth, "Body match", "A café unique 865 in the body");
        mvc.perform(write(auth, post(DOCS + "/" + bodyOnlyId + "/publish"), Map.of("draftRevision", 1)))
                .andExpect(status().isOk());
        mvc.perform(get(API + "/search").param("q", "CAFé UNIQUE 865").param("size", "1").session(auth.session()))
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items[0].id").value(id))
                .andExpect(jsonPath("$.items[0].snippet").value("🧭".repeat(70) + " " + term + " " + "尾".repeat(78)));
        mvc.perform(get(API + "/search").param("q", "CAFé UNIQUE 865").param("size", "1")
                .param("page", "2").session(auth.session()))
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items[0].id").value(bodyOnlyId));

        mvc.perform(write(auth, put(path + "/draft"),
                Map.of("title", "cafe unique 865", "markdown", markdown, "draftRevision", 2)))
                .andExpect(jsonPath("$.status").value("PENDING_CHANGES"));
        mvc.perform(get(API + "/tree").param("view", "manage").session(auth.session()))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].status".formatted(id)).value("PENDING_CHANGES"));
        mvc.perform(write(auth, post(path + "/publish"), Map.of("draftRevision", 3)))
                .andExpect(jsonPath("$.version.versionNo").value(2));
        mvc.perform(write(auth, put(path + "/draft"),
                Map.of("title", "cafe unique 865", "markdown", markdown + " ", "draftRevision", 4)))
                .andExpect(jsonPath("$.status").value("PENDING_CHANGES"));
    }

    @Test
    void rollsBackPublicationWhenProjectionFails() throws Exception {
        Token auth = login();
        String id = create(auth, "Rollback original", "rollbackOriginal");
        String doc = DOCS + "/" + id;
        mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 1))).andExpect(status().isOk());
        mvc.perform(write(auth, put(doc + "/draft"),
                Map.of("title", "Rejected projection", "markdown", "rollbackRejected", "draftRevision", 2)))
                .andExpect(status().isOk());
        jdbc.sql("ALTER TABLE kb_search_entry ADD CONSTRAINT test_search_failure CHECK (title <> 'Rejected projection')")
                .update();
        try {
            mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 3)))
                    .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
            mvc.perform(get(doc + "/versions").session(auth.session())).andExpect(jsonPath("$.total").value(1));
            mvc.perform(get(doc + "/draft").session(auth.session())).andExpect(jsonPath("$.draftRevision").value(3))
                    .andExpect(jsonPath("$.publishedVersionNo").value(1));
            mvc.perform(get(API + "/search").param("q", "rollbackOriginal").session(auth.session()))
                    .andExpect(jsonPath("$.items[0].versionNo").value(1));
            assertThat(jdbc.sql("SELECT version_no FROM kb_document_publication WHERE document_id = :id")
                    .param("id", id).query(Integer.class).list()).containsExactly(1);
        } finally {
            jdbc.sql("ALTER TABLE kb_search_entry DROP CHECK test_search_failure").update();
        }
    }

    @Test
    void renamesDirectoriesAndDeletesDocumentsWithoutLeavingVersionsOrSearchResults() throws Exception {
        Token auth = login();
        String parent = createDirectory(auth, null, "Management references");
        String child = createDirectory(auth, parent, "Operations");
        createDirectory(auth, parent, "Références");
        String parentPath = DIRECTORIES + "/" + parent;
        String childPath = DIRECTORIES + "/" + child;
        String id = create(auth, child, "Runbook", "adminRemovalMarker");
        String doc = DOCS + "/" + id;
        mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 1))).andExpect(status().isOk());
        mvc.perform(write(auth, put(doc + "/draft"),
                Map.of("title", "New runbook", "markdown", "adminRemovalMarker updated", "draftRevision", 2)))
                .andExpect(status().isOk());
        mvc.perform(write(auth, post(doc + "/publish"), Map.of("draftRevision", 3)))
                .andExpect(jsonPath("$.version.versionNo").value(2));

        mvc.perform(write(auth, patch(childPath), Map.of("name", "Re\u0301Fe\u0301RENCES")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DIRECTORY_NAME_CONFLICT"));
        mvc.perform(write(auth, patch(childPath), Map.of("name", "Operations")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(child));
        for (String view : new String[]{"read", "manage"}) {
            mvc.perform(get(API + "/tree").param("view", view).session(auth.session()))
                    .andExpect(jsonPath("$.items[?(@.id == '%s')].children[?(@.id == '%s')].name".formatted(parent, child))
                            .value("Operations"));
        }
        mvc.perform(write(auth, patch(childPath), Map.of("name", "  operations  ")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(child))
                .andExpect(jsonPath("$.parentId").value(parent)).andExpect(jsonPath("$.name").value("operations"))
                .andExpect(jsonPath("$.visibleInRead").value(true));
        for (String view : new String[]{"read", "manage"}) {
            mvc.perform(get(API + "/tree").param("view", view).session(auth.session()))
                    .andExpect(jsonPath("$.items[?(@.id == '%s')].children[?(@.id == '%s')].name".formatted(parent, child))
                            .value("operations"));
        }
        mvc.perform(get(API + "/search").param("q", "adminRemovalMarker").session(auth.session()))
                .andExpect(jsonPath("$.items[0].id").value(id))
                .andExpect(jsonPath("$.items[0].breadcrumb[1].name").value("operations"));
        mvc.perform(auth.apply(delete(parentPath))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DIRECTORY_NOT_EMPTY"));
        mvc.perform(auth.apply(delete(childPath))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DIRECTORY_NOT_EMPTY"));
        mvc.perform(auth.apply(delete(doc))).andExpect(status().isNoContent());
        for (String detail : new String[]{"", "/draft", "/versions", "/versions/1", "/versions/2", "/versions/1/export"}) {
            mvc.perform(get(doc + detail).session(auth.session())).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
        }
        mvc.perform(auth.apply(delete(doc))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
        mvc.perform(get(API + "/search").param("q", "adminRemovalMarker").session(auth.session()))
                .andExpect(jsonPath("$.total").value(0));
        assertThat(jdbc.sql("SELECT count(*) FROM kb_document_version WHERE document_id = :id")
                .param("id", id).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM kb_search_entry WHERE document_id = :id")
                .param("id", id).query(Long.class).single()).isZero();

        String draft = DOCS + "/" + create(auth, child, "Hidden draft", "");
        mvc.perform(write(auth, patch(draft + "/visibility"), Map.of("visibleInRead", false))).andExpect(status().isOk());
        mvc.perform(auth.apply(delete(childPath))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DIRECTORY_NOT_EMPTY"));
        mvc.perform(auth.apply(delete(draft))).andExpect(status().isNoContent());
        mvc.perform(auth.apply(delete(childPath))).andExpect(status().isNoContent());
        mvc.perform(auth.apply(delete(childPath))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DIRECTORY_NOT_FOUND"));
        for (String view : new String[]{"read", "manage"}) {
            mvc.perform(get(API + "/tree").param("view", view).session(auth.session()))
                    .andExpect(jsonPath("$.items[?(@.id == '%s')].children[?(@.id == '%s')]".formatted(parent, child))
                            .isEmpty());
        }
        String root = DIRECTORIES + "/00000000-0000-0000-0000-000000000001";
        mvc.perform(auth.apply(delete(root))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(write(auth, patch(root), Map.of("name", "New root"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(write(auth, patch(root + "/visibility"), Map.of("visibleInRead", false)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        String raceDirectory = createDirectory(auth, null, "Concurrent directory removal");
        String racePath = DIRECTORIES + "/" + raceDirectory;
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var deletion = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return mvc.perform(auth.apply(delete(racePath))).andReturn().getResponse().getStatus();
            });
            var creation = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return mvc.perform(write(auth, post(DOCS), Map.of("directoryId", raceDirectory, "title", "New draft")))
                        .andReturn().getResponse().getStatus();
            });
            int deleted = deletion.get(20, TimeUnit.SECONDS);
            int created = creation.get(20, TimeUnit.SECONDS);
            assertThat(created).isEqualTo(deleted == 204 ? 404 : 201);
            assertThat(deleted).isIn(204, 409);
        }
    }

    @Test
    void appliesDocumentAndAncestorVisibilityBeforeReturningOrPagingReadResults() throws Exception {
        Token auth = login();
        String parent = createDirectory(auth, null, "Visibility parent");
        String child = createDirectory(auth, parent, "Visibility child");
        String term = "read-policy-marker";
        String inherited = create(auth, child, term + " inherited", "Inherited body");
        String selfHidden = create(auth, child, term + " document switch", "Independently hidden body");
        String rootDoc = create(auth, "Visible root document", term);
        for (String id : new String[]{inherited, selfHidden, rootDoc}) {
            mvc.perform(write(auth, post(DOCS + "/" + id + "/publish"), Map.of("draftRevision", 1)))
                    .andExpect(status().isOk());
        }

        String selfPath = DOCS + "/" + selfHidden;
        String visibilityPath = selfPath + "/visibility";
        mvc.perform(patch(visibilityPath).session(auth.session()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"visibleInRead\":false}")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(write(csrf(null), patch(visibilityPath), Map.of("visibleInRead", false)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(write(auth, patch(visibilityPath), Map.of())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.fieldErrors[0].field").value("visibleInRead"));
        mvc.perform(write(auth, patch(visibilityPath), Map.of("visibleInRead", "false")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        for (int request = 0; request < 2; request++) {
            mvc.perform(write(auth, patch(visibilityPath), Map.of("visibleInRead", false)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(selfHidden))
                    .andExpect(jsonPath("$.visibleInRead").value(false));
        }
        mvc.perform(get(selfPath).session(auth.session())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_PUBLISHED"));
        mvc.perform(get(selfPath + "/draft").session(auth.session())).andExpect(jsonPath("$.draftRevision").value(2))
                .andExpect(jsonPath("$.publishedVersionNo").value(1)).andExpect(jsonPath("$.status").value("PUBLISHED"));
        mvc.perform(get(selfPath + "/versions/1").session(auth.session())).andExpect(status().isOk());
        mvc.perform(write(auth, put(selfPath + "/draft"), Map.of("title", term + " hidden edit",
                "markdown", "Edited while hidden", "draftRevision", 2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.draftRevision").value(3));
        mvc.perform(write(auth, post(selfPath + "/publish"), Map.of("draftRevision", 3)))
                .andExpect(jsonPath("$.version.versionNo").value(2));
        mvc.perform(get(selfPath).session(auth.session())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_PUBLISHED"));

        String directoryVisibility = DIRECTORIES + "/" + parent + "/visibility";
        mvc.perform(write(auth, patch(directoryVisibility), Map.of("visibleInRead", false)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(parent))
                .andExpect(jsonPath("$.visibleInRead").value(false));
        String whileHidden = create(auth, child, "Published while ancestor hidden", term);
        mvc.perform(write(auth, post(DOCS + "/" + whileHidden + "/publish"), Map.of("draftRevision", 1)))
                .andExpect(status().isOk());
        mvc.perform(get(DOCS + "/" + inherited).session(auth.session())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_PUBLISHED"));
        mvc.perform(get(DOCS + "/" + whileHidden).session(auth.session())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_PUBLISHED"));
        mvc.perform(get(API + "/tree").session(auth.session()))
                .andExpect(jsonPath("$.items[?(@.id == '%s')]".formatted(parent)).isEmpty());
        mvc.perform(get(API + "/tree").param("view", "manage").session(auth.session()))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].visibleInRead".formatted(parent)).value(false))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].children[0].visibleInRead".formatted(parent)).value(true))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].children[0].children[?(@.id == '%s')].visibleInRead"
                        .formatted(parent, selfHidden)).value(false));
        mvc.perform(get(API + "/search").param("q", term).param("size", "1").session(auth.session()))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(rootDoc));
        mvc.perform(get(API + "/search").param("q", term).param("size", "1").param("page", "2").session(auth.session()))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items").isEmpty());

        mvc.perform(write(auth, patch(directoryVisibility), Map.of("visibleInRead", true))).andExpect(status().isOk());
        mvc.perform(get(DOCS + "/" + inherited).session(auth.session())).andExpect(status().isOk());
        mvc.perform(get(DOCS + "/" + whileHidden).session(auth.session())).andExpect(status().isOk());
        mvc.perform(get(selfPath).session(auth.session())).andExpect(status().isNotFound());
        mvc.perform(get(API + "/search").param("q", term).session(auth.session()))
                .andExpect(jsonPath("$.total").value(3));
        mvc.perform(write(auth, patch(visibilityPath), Map.of("visibleInRead", true))).andExpect(status().isOk());
        mvc.perform(get(selfPath).session(auth.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versionNo").value(2));
        mvc.perform(get(API + "/search").param("q", term).session(auth.session()))
                .andExpect(jsonPath("$.total").value(4));
    }

    @Test
    void countsEveryPublicationByShanghaiDateAndRetainsDeletedHistory() throws Exception {
        String path = DOCS + "/writing-activity";
        mvc.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
        // Reuse the stored principal to avoid consuming the suite's login rate limit.
        var principal = accounts.loadUserByUsername("owner");
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        Token auth = csrf(session);
        var zone = ZoneId.of("Asia/Shanghai");
        var beforeRequest = LocalDate.now(zone);
        JsonNode baseline = body(mvc.perform(get(path).session(session)).andExpect(status().isOk()).andReturn());
        var today = LocalDate.parse(baseline.get("endDate").asText());
        var start = LocalDate.parse(baseline.get("startDate").asText());
        assertThat(today).isIn(beforeRequest, LocalDate.now(zone));
        assertThat(start).isEqualTo(today.plusDays(1).minusYears(1));

        String first = create(auth, "多版本文档", "第一版");
        String hidden = create(auth, "阅读页隐藏", "仍计入统计");
        String other = create(auth, "连续编写", "连续");
        String boundary = create(auth, "起始日发布", "计入统计");
        String removed = create(auth, "永久删除", "删除后仍计入统计");
        String future = create(auth, "统计截止日之后发布", "超出统计窗口");
        String expired = create(auth, "统计起始日之前发布", "超出统计窗口");
        String old = create(auth, "统计期前创建", "旧草稿");
        create(auth, "未发布", "草稿");
        jdbc.sql("UPDATE kb_document SET created_at = :at WHERE id = :id")
                .param("at", DatabaseValues.utcDateTime(start.atStartOfDay(zone).toInstant().minusNanos(1000)))
                .param("id", old).update();
        for (String id : new String[] {first, hidden, other, boundary, removed, future, expired, old}) {
            mvc.perform(write(auth, post(DOCS + "/" + id + "/publish"), Map.of("draftRevision", 1)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.created").value(true));
        }
        mvc.perform(write(auth, patch(DOCS + "/" + hidden + "/visibility"), Map.of("visibleInRead", false)))
                .andExpect(status().isOk());
        mvc.perform(write(auth, put(DOCS + "/" + first + "/draft"), Map.of(
                "title", "多版本文档", "markdown", "发布第二版", "draftRevision", 2)))
                .andExpect(status().isOk());
        mvc.perform(write(auth, post(DOCS + "/" + first + "/publish"), Map.of("draftRevision", 3)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version.versionNo").value(2));
        mvc.perform(write(auth, post(DOCS + "/" + first + "/publish"), Map.of("draftRevision", 4)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.created").value(false));

        for (var item : Map.of(first, today.minusDays(5), hidden, today.minusDays(5), old, today.minusDays(5),
                other, today.minusDays(6), boundary, start, removed, today.minusDays(7),
                future, today.plusDays(1), expired, start.minusDays(1)).entrySet()) {
            setPublicationDate(item.getKey(), 1, item.getValue(), zone);
        }
        setPublicationDate(first, 2, today.minusDays(4), zone);

        var beforeDeletion = body(mvc.perform(get(path).session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeZone").value(zone.getId()))
                .andExpect(jsonPath("$.totalDocuments").value(baseline.get("totalDocuments").asInt() + 7))
                .andExpect(jsonPath("$.writingDays").value(baseline.get("writingDays").asInt() + 5))
                .andExpect(jsonPath("$.days[0].date").value(start.toString()))
                .andExpect(jsonPath("$.days[1].date").value(today.minusDays(7).toString()))
                .andExpect(jsonPath("$.days[2].date").value(today.minusDays(6).toString()))
                .andExpect(jsonPath("$.days[3].date").value(today.minusDays(5).toString()))
                .andExpect(jsonPath("$.days[3].documentCount").value(3))
                .andExpect(jsonPath("$.days[4].date").value(today.minusDays(4).toString()))
                .andExpect(jsonPath("$.days[4].documentCount").value(1))
                .andReturn());
        // Other tests may have published today. The latest streak then remains the baseline streak.
        int expectedStreak = baseline.get("days").isEmpty() ? 4 : baseline.get("consecutiveDays").asInt();
        assertThat(beforeDeletion.get("consecutiveDays").asInt()).isEqualTo(expectedStreak);

        for (String id : new String[] {first, removed}) {
            mvc.perform(auth.apply(delete(DOCS + "/" + id))).andExpect(status().isNoContent());
            mvc.perform(get(DOCS + "/" + id + "/versions").session(auth.session())).andExpect(status().isNotFound());
        }
        var afterDeletion = body(mvc.perform(get(path).session(auth.session())).andExpect(status().isOk()).andReturn());
        assertThat(afterDeletion).isEqualTo(beforeDeletion);
    }

    private void setPublicationDate(String documentId, int version, LocalDate date, ZoneId zone) {
        int updated = jdbc.sql("UPDATE kb_document_publication SET published_at = :at WHERE document_id = :id AND version_no = :version")
                .param("at", DatabaseValues.utcDateTime(date.atStartOfDay(zone).toInstant()))
                .param("id", documentId).param("version", version).update();
        assertThat(updated).isEqualTo(1);
    }

    private MockMultipartFile file(String filename, byte[] bytes) {
        return new MockMultipartFile("file", filename, MediaType.APPLICATION_OCTET_STREAM_VALUE, bytes);
    }

    private Token login() throws Exception {
        Token anonymous = csrf(null);
        mvc.perform(anonymous.apply(loginRequest("integration-test-password"))).andExpect(status().isNoContent());
        return csrf(anonymous.session());
    }

    private MockHttpServletRequestBuilder loginRequest(String password) {
        return post(AUTH + "/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", "owner").param("password", password);
    }

    private Token csrf(MockHttpSession session) throws Exception {
        var request = get(AUTH + "/csrf");
        if (session != null) {
            request.session(session);
        }
        var result = mvc.perform(request).andExpect(status().isOk()).andReturn();
        return new Token((MockHttpSession) result.getRequest().getSession(false), field(result, "headerName"),
                field(result, "token"));
    }

    private MockHttpServletRequestBuilder write(Token token, MockHttpServletRequestBuilder request, Map<String, ?> data)
            throws Exception {
        return token.apply(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(data)));
    }

    private String create(Token token, String title, String markdown) throws Exception {
        return create(token, null, title, markdown);
    }

    private String create(Token token, String directory, String title, String markdown) throws Exception {
        Map<String, ?> data = directory == null ? Map.of("title", title, "markdown", markdown)
                : Map.of("directoryId", directory, "title", title, "markdown", markdown);
        return field(mvc.perform(write(token, post(DOCS), data)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.directoryId").value(directory)).andReturn(), "id");
    }

    private String createDirectory(Token token, String parent, String name) throws Exception {
        Map<String, ?> data = parent == null ? Map.of("name", name) : Map.of("parentId", parent, "name", name);
        return field(mvc.perform(write(token, post(DIRECTORIES), data)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibleInRead").value(true)).andReturn(), "id");
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private String field(MvcResult result, String key) throws Exception {
        return body(result).path(key).asText();
    }

    private record Token(MockHttpSession session, String header, String value) {
        MockHttpServletRequestBuilder apply(MockHttpServletRequestBuilder request) {
            return request.session(session).header(header, value);
        }
    }
}
