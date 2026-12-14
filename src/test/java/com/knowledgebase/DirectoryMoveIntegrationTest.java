package com.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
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
class DirectoryMoveIntegrationTest {
    private static final String API = "/api/v1";
    private static final String DIRECTORIES = API + "/directories";
    private static final IntegrationDatabase database = new IntegrationDatabase();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws SQLException {
        database.configure(registry);
    }

    @AfterAll
    static void closeDatabase() throws SQLException {
        database.close();
    }

    @Test
    void movesSubtreeAndRecomputesReadVisibilityAndBreadcrumbs() throws Exception {
        Token auth = login();
        String origin = createDirectory(auth, null, "原目录");
        String target = createDirectory(auth, null, "隐藏目录");
        String moving = createDirectory(auth, origin, "原名称");
        String child = createDirectory(auth, moving, "子目录");
        createDirectory(auth, target, "Références");
        String location = DIRECTORIES + "/" + moving + "/location";
        String docs = API + "/documents";
        String id = body(mvc.perform(write(auth, post(docs), Map.of(
                "directoryId", child, "title", "目录移动说明", "markdown", "move-visibility-marker")))
                .andExpect(status().isCreated()).andReturn()).path("id").asText();
        String document = docs + "/" + id;
        mvc.perform(write(auth, post(document + "/publish"), Map.of("draftRevision", 1))).andExpect(status().isOk());
        mvc.perform(write(auth, patch(DIRECTORIES + "/" + target + "/visibility"), Map.of("visibleInRead", false)))
                .andExpect(status().isOk());

        mvc.perform(patch(location).session(auth.session())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(write(auth, patch(location), Map.of("name", "新名称"))).andExpect(status().isBadRequest());
        mvc.perform(move(auth, moving, target, "a/b")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.fieldErrors[0].field").value("name"));
        mvc.perform(move(auth, moving, UUID.randomUUID().toString(), "新名称"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PARENT_DIRECTORY_NOT_FOUND"));
        mvc.perform(move(auth, UUID.randomUUID().toString(), target, "新名称"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DIRECTORY_NOT_FOUND"));
        mvc.perform(move(auth, "00000000-0000-0000-0000-000000000001", target, "新名称"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        for (String destination : new String[]{moving, child}) {
            mvc.perform(move(auth, moving, destination, "新名称"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DIRECTORY_MOVE_CYCLE"));
        }
        mvc.perform(move(auth, moving, target, "Re\u0301Fe\u0301RENCES"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DIRECTORY_NAME_CONFLICT"));
        mvc.perform(search(auth)).andExpect(jsonPath("$.items[0].breadcrumb[0].id").value(origin))
                .andExpect(jsonPath("$.items[0].breadcrumb[1].name").value("原名称"));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(move(auth, moving, target, "  新名称  ")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(moving)).andExpect(jsonPath("$.parentId").value(target))
                    .andExpect(jsonPath("$.name").value("新名称")).andExpect(jsonPath("$.visibleInRead").value(true));
        }
        String branch = "$.items[?(@.id == '%s')].children[?(@.id == '%s')]".formatted(target, moving);
        mvc.perform(get(API + "/tree").param("view", "manage").session(auth.session()))
                .andExpect(jsonPath(branch + ".children[0].id").value(child))
                .andExpect(jsonPath(branch + ".children[0].children[0].id").value(id));
        mvc.perform(get(document).session(auth.session())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_PUBLISHED"));
        mvc.perform(search(auth)).andExpect(jsonPath("$.total").value(0));

        mvc.perform(move(auth, moving, null, "新名称")).andExpect(status().isOk())
                .andExpect(jsonPath("$.parentId").value((Object) null));
        mvc.perform(get(document).session(auth.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.versionNo").value(1));
        mvc.perform(search(auth)).andExpect(jsonPath("$.items[0].breadcrumb[0].id").value(moving))
                .andExpect(jsonPath("$.items[0].breadcrumb[0].name").value("新名称"))
                .andExpect(jsonPath("$.items[0].breadcrumb[1].id").value(child));
    }

    @Test
    void rejectsOneOfTwoConcurrentCycleFormingMoves() throws Exception {
        Token auth = login();
        String first = createDirectory(auth, null, "并发目录一");
        String second = createDirectory(auth, null, "并发目录二");
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> concurrentMove(auth, first, second, "并发目录一", start));
            var b = executor.submit(() -> concurrentMove(auth, second, first, "并发目录二", start));
            var results = new MvcResult[]{a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)};
            assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
            for (var result : results) {
                if (result.getResponse().getStatus() == 409) {
                    assertThat(body(result).path("code").asText()).isEqualTo("DIRECTORY_MOVE_CYCLE");
                }
            }
        }
        mvc.perform(get(API + "/tree").param("view", "manage").session(auth.session())).andExpect(status().isOk());
    }

    private MvcResult concurrentMove(Token auth, String id, String parent, String name, CyclicBarrier start)
            throws Exception {
        start.await(10, TimeUnit.SECONDS);
        return mvc.perform(move(auth, id, parent, name)).andReturn();
    }

    private MockHttpServletRequestBuilder search(Token auth) {
        return get(API + "/search").param("q", "move-visibility-marker").session(auth.session());
    }

    private MockHttpServletRequestBuilder move(Token auth, String id, String parentId, String name) throws Exception {
        var input = json.createObjectNode().put("parentId", parentId).put("name", name);
        return write(auth, patch(DIRECTORIES + "/" + id + "/location"), input);
    }

    private String createDirectory(Token auth, String parentId, String name) throws Exception {
        var input = json.createObjectNode().put("parentId", parentId).put("name", name);
        return body(mvc.perform(write(auth, post(DIRECTORIES), input)).andExpect(status().isCreated())
                .andReturn()).path("id").asText();
    }

    private MockHttpServletRequestBuilder write(Token auth, MockHttpServletRequestBuilder request, Object input)
            throws Exception {
        return request.session(auth.session()).header(auth.header(), auth.value()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(input));
    }

    private Token login() throws Exception {
        String csrfPath = API + "/auth/csrf";
        var request = mvc.perform(get(csrfPath)).andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) request.getRequest().getSession(false);
        JsonNode before = body(request);
        mvc.perform(post(API + "/auth/login").session(session).header(before.path("headerName").asText(),
                before.path("token").asText()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", "owner").param("password", "integration-test-password")).andExpect(status().isNoContent());
        JsonNode after = body(mvc.perform(get(csrfPath).session(session)).andExpect(status().isOk()).andReturn());
        return new Token(session, after.path("headerName").asText(), after.path("token").asText());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private record Token(MockHttpSession session, String header, String value) {}
}
