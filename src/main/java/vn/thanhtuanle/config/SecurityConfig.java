package vn.thanhtuanle.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import vn.thanhtuanle.oj.common.security.OjJwtAuthenticationFilter;
import vn.thanhtuanle.oj.common.web.security.OjAccessDeniedHandler;
import vn.thanhtuanle.oj.common.web.security.OjAuthenticationEntryPoint;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final OjJwtAuthenticationFilter jwtAuthFilter;
    private final OjAuthenticationEntryPoint authenticationEntryPoint;
    private final OjAccessDeniedHandler accessDeniedHandler;
    private static final String[] WHITE_LIST = {
            "/h2-console/**",
            "/swagger-ui/**",
            "/v3/api-docs/**",
            // Observability endpoints for Prometheus scrape + ops (T5-11). Metric/health data
            // only; other actuator endpoints (env, beans, …) stay authenticated.
            "/actuator/prometheus",
            "/actuator/metrics",
            "/actuator/metrics/**",
            "/actuator/health",
            "/actuator/health/**",
    };

    private static final String[] PROBLEMS = {"/api/v1/problems", "/api/v1/problems/**"};
    private static final String[] CONTESTS = {"/api/v1/contests", "/api/v1/contests/**"};
    private static final String LEADERBOARD = "/api/v1/leaderboard";

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                // CORS is answered by the api-gateway (oj-api-gateway), the only public entry point.
                // Emitting it here as well would give the browser a duplicate
                // Access-Control-Allow-Origin, which it rejects.
                .cors(AbstractHttpConfigurer::disable)
                .headers(headers -> headers
                        .frameOptions(HeadersConfigurer.FrameOptionsConfig::disable))
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(WHITE_LIST).permitAll()
                        // Public to read (an endpoint that is not says so with @PreAuthorize).
                        .requestMatchers(HttpMethod.GET, PROBLEMS).permitAll()
                        .requestMatchers(HttpMethod.HEAD, PROBLEMS).permitAll()
                        .requestMatchers(HttpMethod.GET, CONTESTS).permitAll()
                        .requestMatchers(HttpMethod.HEAD, CONTESTS).permitAll()
                        .requestMatchers(HttpMethod.GET, LEADERBOARD).permitAll()
                        .requestMatchers(HttpMethod.HEAD, LEADERBOARD).permitAll()
                        // @PreAuthorize names each write's exact permission, but runs after an upload (up to 55 MB) is
                        // on disk: a caller who can write no problem at all is refused here, before the body is read.
                        .requestMatchers(PROBLEMS)
                        .hasAnyAuthority("problem:create", "problem:update", "problem:delete")
                        .anyRequest().authenticated())
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
