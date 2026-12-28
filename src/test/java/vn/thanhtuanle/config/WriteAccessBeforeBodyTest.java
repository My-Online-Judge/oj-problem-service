package vn.thanhtuanle.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import vn.thanhtuanle.oj.common.security.OjJwtAuthenticationFilter;
import vn.thanhtuanle.oj.common.web.security.OjAccessDeniedHandler;
import vn.thanhtuanle.oj.common.web.security.OjAuthenticationEntryPoint;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A write that will be refused is refused by the filter chain, before Spring reads (and spools to disk) its body. No
 * controller is loaded: a request the chain lets through answers 404 here, so 401 and 403 can only be the chain's.
 */
@WebMvcTest(controllers = WriteAccessBeforeBodyTest.NoController.class)
@Import({SecurityConfig.class, OjJwtAuthenticationFilter.class,
        OjAuthenticationEntryPoint.class, OjAccessDeniedHandler.class})
@ActiveProfiles("test")
class WriteAccessBeforeBodyTest {

    static class NoController {
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;
    @MockitoBean
    private UserDetailsService userDetailsService;

    private void expect(String method, String path, int status) throws Exception {
        mockMvc.perform(request(HttpMethod.valueOf(method), path)).andExpect(status().is(status));
    }

    @ParameterizedTest
    @CsvSource({"POST,/api/v1/problems", "POST,/api/v1/problems/import", "PUT,/api/v1/problems/two-sum/checker",
            "POST,/api/v1/problems/two-sum/test-cases", "DELETE,/api/v1/problems/two-sum",
            "POST,/api/v1/contests", "POST,/api/v1/contests/spring/enroll"})
    void anonymousWriteIsRefusedByTheChain(String method, String path) throws Exception {
        expect(method, path, 401);
    }

    @ParameterizedTest
    @CsvSource({"POST,/api/v1/problems", "POST,/api/v1/problems/import", "PUT,/api/v1/problems/two-sum/checker"})
    @WithMockUser(authorities = "submission:create")
    void problemWriteWithoutAProblemPermissionIsRefusedByTheChain(String method, String path) throws Exception {
        expect(method, path, 403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"problem:create", "problem:update", "problem:delete"})
    void problemWriteWithAProblemPermissionPassesTheChain(String authority) throws Exception {
        mockMvc.perform(request(HttpMethod.POST, "/api/v1/problems/import")
                        .with(user("editor").authorities(new SimpleGrantedAuthority(authority))))
                .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(authorities = "submission:create")
    void signedInUserMayStillEnroll() throws Exception {
        expect("POST", "/api/v1/contests/spring/enroll", 404);
    }

    @ParameterizedTest
    @CsvSource({"GET,/api/v1/problems", "GET,/api/v1/problems/two-sum", "HEAD,/api/v1/problems", "GET,/api/v1/contests",
            "GET,/api/v1/contests/spring/scoreboard"})
    void anonymousReadStillPassesTheChain(String method, String path) throws Exception {
        expect(method, path, 404);
    }
}
