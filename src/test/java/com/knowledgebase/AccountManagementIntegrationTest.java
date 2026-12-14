package com.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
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
class AccountManagementIntegrationTest {
    private static final String AUTH = "/api/v1/auth";
    private static final String ME = AUTH + "/me";
    private static final String PROFILE = AUTH + "/profile";
    private static final String PASSWORD = AUTH + "/password";
    private static final String AVATAR = AUTH + "/avatar";
    private static final String ORIGINAL = "integration-test-password";
    private static final IntegrationDatabase database = new IntegrationDatabase();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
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
    void persistsProfileAndAvatarAndKeepsOnlyTheSessionThatUpdatesCredentials() throws Exception {
        mvc.perform(patch(PROFILE)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(put(PASSWORD)).andExpect(status().isUnauthorized());
        mvc.perform(multipart(AVATAR)).andExpect(status().isUnauthorized());
        mvc.perform(get(AVATAR)).andExpect(status().isUnauthorized());
        Token current = login("owner", ORIGINAL);
        Token other = login("owner", ORIGINAL);
        String accountId = jdbc.sql("SELECT id FROM app_user").query(String.class).single();

        mvc.perform(get(ME).session(current.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value((Object) null)).andExpect(jsonPath("$.avatarUrl").value((Object) null));
        mvc.perform(patch(PROFILE).session(current.session())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(write(current, patch(PROFILE), Map.of("displayName", "😀".repeat(81), "username", "owner")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(write(current, patch(PROFILE), Map.of("displayName", "\u0007笔记", "username", "owner")))
                .andExpect(status().isBadRequest());
        mvc.perform(write(current, patch(PROFILE), Map.of("displayName", "　笔记😀  ", "username", "owner")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("笔记😀"));
        mvc.perform(get(ME).session(other.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("笔记😀"));

        mvc.perform(get(AVATAR).session(current.session())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AVATAR_NOT_FOUND"));
        mvc.perform(multipart(AVATAR).file(file(new byte[0])).session(current.session()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(current.apply(multipart(AVATAR).file(file(new byte[512 * 1024 + 1]))))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        for (byte[] invalid : new byte[][] {new byte[0], image("gif", 2), image("png", 2049)}) {
            mvc.perform(current.apply(multipart(AVATAR).file(file(invalid))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_AVATAR"));
        }
        String pngUrl = upload(current, image("png", 2), "image/png");
        String jpegUrl = upload(current, image("jpeg", 2), "image/jpeg");
        byte[] webp = Base64.getDecoder().decode("UklGRiIAAABXRUJQVlA4IBYAAAAwAQCdASoBAAEADsD+JaQAA3AAAAAA");
        String webpUrl = upload(current, webp, "image/webp");
        assertThat(webpUrl).isNotIn(pngUrl, jpegUrl);
        mvc.perform(get(pngUrl).session(current.session())).andExpect(status().isOk())
                .andExpect(content().bytes(webp));

        var doc = write(current, post("/api/v1/documents"), Map.of("title", "笔记", "markdown", "正文"));
        String id = field(mvc.perform(doc).andExpect(status().isCreated()).andReturn(), "id");
        mvc.perform(write(current, patch(PROFILE), Map.of(
                "displayName", "改名", "username", "editor", "currentPassword", "wrong")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_INVALID"));
        mvc.perform(get(ME).session(current.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("owner")).andExpect(jsonPath("$.displayName").value("笔记😀"));
        mvc.perform(write(current, patch(PROFILE), Map.of(
                "displayName", "笔记😀", "username", " editor ", "currentPassword", ORIGINAL)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("editor"));
        mvc.perform(get(ME).session(other.session())).andExpect(status().isUnauthorized());
        mvc.perform(write(current, post("/api/v1/documents/" + id + "/publish"), Map.of("draftRevision", 1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version.publishedBy").value("editor"));
        assertThat(jdbc.sql("SELECT published_by FROM kb_document_version").query(String.class).single()).isEqualTo(accountId);

        mvc.perform(write(current, put(PASSWORD), Map.of("currentPassword", ORIGINAL, "newPassword", "密".repeat(25))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details.fieldErrors[0].field").value("newPassword"));
        Token competing = login("editor", ORIGINAL);
        String newPassword = racePasswordUpdates(current, competing);
        Token updated = newPassword.equals("new-password-one") ? current : competing;
        Token stale = updated == current ? competing : current;
        mvc.perform(get(ME).session(updated.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").value(webpUrl));
        mvc.perform(get(ME).session(stale.session())).andExpect(status().isUnauthorized());
        mvc.perform(updated.apply(post(AUTH + "/logout"))).andExpect(status().isNoContent());
        mvc.perform(csrf(null).apply(loginRequest("owner", newPassword))).andExpect(status().isUnauthorized());
        mvc.perform(csrf(null).apply(loginRequest("editor", ORIGINAL))).andExpect(status().isUnauthorized());
        Token relogged = login("editor", newPassword);
        mvc.perform(get(webpUrl).session(relogged.session())).andExpect(status().isOk())
                .andExpect(content().contentType("image/webp")).andExpect(content().bytes(webp));
        for (int attempt = 0; attempt < 10; attempt++) {
            mvc.perform(write(relogged, put(PASSWORD), Map.of("currentPassword", "wrong", "newPassword", ORIGINAL)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_INVALID"));
        }
        mvc.perform(write(relogged, put(PASSWORD), Map.of("currentPassword", newPassword, "newPassword", ORIGINAL)))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    private String racePasswordUpdates(Token current, Token competing) throws Exception {
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> changePassword(current, "new-password-one", start));
            var second = executor.submit(() -> changePassword(competing, "new-password-two", start));
            int firstStatus = first.get(10, TimeUnit.SECONDS);
            int secondStatus = second.get(10, TimeUnit.SECONDS);
            assertThat(new int[]{firstStatus, secondStatus}).containsExactlyInAnyOrder(204, 401);
            return firstStatus == 204 ? "new-password-one" : "new-password-two";
        }
    }

    private int changePassword(Token token, String password, CyclicBarrier start) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        return mvc.perform(write(token, put(PASSWORD), Map.of("currentPassword", ORIGINAL, "newPassword", password)))
                .andReturn().getResponse().getStatus();
    }

    private String upload(Token token, byte[] bytes, String type) throws Exception {
        String url = field(mvc.perform(token.apply(multipart(AVATAR).file(file(bytes))))
                .andExpect(status().isOk()).andReturn(), "avatarUrl");
        assertThat(url).matches("/api/v1/auth/avatar\\?v=[A-Za-z0-9_-]+");
        mvc.perform(get(url).session(token.session())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType(type)).andExpect(content().bytes(bytes));
        return url;
    }

    private static MockMultipartFile file(byte[] bytes) {
        return new MockMultipartFile("file", "avatar.txt", MediaType.APPLICATION_OCTET_STREAM_VALUE, bytes);
    }

    private static byte[] image(String format, int width) throws Exception {
        var output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(width, 2, BufferedImage.TYPE_INT_RGB), format, output)).isTrue();
        return output.toByteArray();
    }

    private Token login(String username, String password) throws Exception {
        Token anonymous = csrf(null);
        mvc.perform(anonymous.apply(loginRequest(username, password))).andExpect(status().isNoContent());
        return csrf(anonymous.session());
    }

    private MockHttpServletRequestBuilder loginRequest(String username, String password) {
        return post(AUTH + "/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", username).param("password", password);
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

    private String field(MvcResult result, String key) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray()).path(key).asText();
    }

    private record Token(MockHttpSession session, String header, String value) {
        MockHttpServletRequestBuilder apply(MockHttpServletRequestBuilder request) {
            return request.session(session).header(header, value);
        }
    }
}
