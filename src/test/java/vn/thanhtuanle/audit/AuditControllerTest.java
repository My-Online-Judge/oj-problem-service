package vn.thanhtuanle.audit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.thanhtuanle.oj.common.security.OjJwtDecoders;
import vn.thanhtuanle.support.PostgresTest;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** This service's admin actions are recorded in its own table (Flyway V11) and read with audit:read only. */
@AutoConfigureMockMvc
class AuditControllerTest extends PostgresTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    private static RequestPostProcessor admin(String... authorities) {
        return jwt().jwt(t -> t.subject("root").claim(OjJwtDecoders.UID_CLAIM, UUID.randomUUID().toString()))
                .authorities(AuthorityUtils.createAuthorityList(authorities));
    }

    @Test
    void recordsAWriteWithTheStatusItGot() throws Exception {
        jdbc.update("DELETE FROM t_admin_audit");
        mvc.perform(delete("/api/v1/contests/no-such-contest").with(admin("contest:delete")))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/audit/problem").with(admin("audit:read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].method").value("DELETE"))
                .andExpect(jsonPath("$.data[0].path").value("/api/v1/contests/no-such-contest"))
                .andExpect(jsonPath("$.data[0].username").value("root"))
                .andExpect(jsonPath("$.data[0].status").value(404));
        mvc.perform(get("/api/v1/audit/problem").with(admin("contest:delete"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/audit/problem")).andExpect(status().isUnauthorized());
    }
}
