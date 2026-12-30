package vn.thanhtuanle.problem;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import org.springframework.security.oauth2.jwt.JwtDecoder;
import vn.thanhtuanle.oj.common.web.security.OjAccessDeniedHandler;
import vn.thanhtuanle.oj.common.web.security.OjAuthenticationEntryPoint;
import vn.thanhtuanle.oj.common.security.OjJwtAuthenticationFilter;
import vn.thanhtuanle.config.SecurityConfig;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = TestCaseController.class)
@Import({SecurityConfig.class, OjJwtAuthenticationFilter.class,
        OjAuthenticationEntryPoint.class, OjAccessDeniedHandler.class})
@ActiveProfiles("test")
class TestCaseControllerSecurityTest {

    private static final String BASE = "/api/v1/problems/some-slug/test-cases";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private TestCaseService testCaseService;
    @MockBean
    private JwtDecoder jwtDecoder;
    @MockBean
    private UserDetailsService userDetailsService;

    @Test
    void anonymousListTestCasesGets401() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(authorities = "problem:update")
    void listAllowed_whenUserHasProblemUpdatePermission() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isOk());
    }

    @Test
    @WithMockUser(authorities = "ADMIN")
    void listForbidden_whenUserHasOnlyAdminRoleAuthority() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(authorities = "problem:create")
    void listForbidden_whenUserHasWrongPermission() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(authorities = "problem:update")
    void deleteAllowed_whenUserHasProblemUpdatePermission() throws Exception {
        mockMvc.perform(delete(BASE + "/" + UUID.randomUUID()))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(authorities = "role:read")
    void deleteForbidden_whenUserHasWrongPermission() throws Exception {
        mockMvc.perform(delete(BASE + "/" + UUID.randomUUID()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(authorities = "problem:update")
    void patchAllowed_whenUserHasProblemUpdatePermission() throws Exception {
        mockMvc.perform(patch(BASE + "/" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sample\":true}"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(authorities = "role:read")
    void patchForbidden_whenUserHasWrongPermission() throws Exception {
        mockMvc.perform(patch(BASE + "/" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sample\":true}"))
                .andExpect(status().isForbidden());
    }

    private static MockHttpServletRequestBuilder putPoints(String testCases) {
        return MockMvcRequestBuilders.put(BASE + "/points").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"testCases\":" + testCases + "}");
    }

    private static String one(String points) {
        return "{\"" + UUID.randomUUID() + "\":" + points + "}";
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"points\":0}", "{\"points\":1000,\"subtask\":1}", "{\"points\":10,\"subtask\":100}",
            "{\"points\":10,\"subtask\":null}"})
    @WithMockUser(authorities = "problem:update")
    void setPointsAllowed_whenUserHasProblemUpdatePermission(String points) throws Exception {
        mockMvc.perform(putPoints(one(points))).andExpect(status().isOk());
        verify(testCaseService).setPoints(eq("some-slug"), any());
    }

    @Test
    @WithMockUser(authorities = "problem:create")
    void setPointsRequiresProblemUpdate() throws Exception {
        mockMvc.perform(putPoints(one("{\"points\":1}"))).andExpect(status().isForbidden());
    }

    @Test
    void anonymousSetPointsGets401() throws Exception {
        mockMvc.perform(putPoints(one("{\"points\":1}"))).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{\"points\":null}", "{\"points\":-1}", "{\"points\":1001}", "{\"points\":1.5}",
            "{\"points\":1e9}", "{\"points\":\"many\"}", "{\"points\":1,\"subtask\":0}",
            "{\"points\":1,\"subtask\":101}", "{\"points\":1,\"subtask\":1.5}"})
    @WithMockUser(authorities = "problem:update")
    void setPointsRefusesAnInvalidValueWith400(String points) throws Exception {
        mockMvc.perform(putPoints(one(points))).andExpect(status().isBadRequest());
        verifyNoInteractions(testCaseService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "{\"not-an-id\":{\"points\":1}}"})
    @WithMockUser(authorities = "problem:update")
    void setPointsRefusesABodyThatIsNotAMapOfTestCasesWith400(String testCases) throws Exception {
        mockMvc.perform(putPoints(testCases)).andExpect(status().isBadRequest());
        verifyNoInteractions(testCaseService);
    }

    @Test
    @WithMockUser(authorities = "problem:update")
    void getOneAllowed_whenUserHasProblemUpdatePermission() throws Exception {
        mockMvc.perform(get(BASE + "/" + UUID.randomUUID())).andExpect(status().isOk());
    }

    @Test
    @WithMockUser(authorities = "problem:create")
    void getOneRequiresProblemUpdate() throws Exception {
        mockMvc.perform(get(BASE + "/" + UUID.randomUUID())).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(authorities = "problem:update")
    void updateAllowed_whenUserHasProblemUpdatePermission() throws Exception {
        mockMvc.perform(put(BASE + "/" + UUID.randomUUID(), "a", "b")).andExpect(status().isOk());
    }

    @Test
    @WithMockUser(authorities = "problem:create")
    void updateRequiresProblemUpdate() throws Exception {
        mockMvc.perform(put(BASE + "/" + UUID.randomUUID(), "a", "b")).andExpect(status().isForbidden());
    }

    private static MockHttpServletRequestBuilder put(
            String url, String input, String output) {
        return multipart(HttpMethod.PUT, url)
                .file(new MockMultipartFile("input", input.getBytes()))
                .file(new MockMultipartFile("output", output.getBytes()))
                .with(csrf());
    }
}
