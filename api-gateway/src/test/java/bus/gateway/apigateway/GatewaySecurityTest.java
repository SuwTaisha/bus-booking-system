package bus.gateway.apigateway;


import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "eureka.client.enabled=false",
                "spring.cloud.discovery.enabled=false",
                "app.jwt.secret=test-secret-test-secret-test-secret-123",
                "app.jwt.issuer=bus-auth-service",
                "spring.cloud.gateway.server.webflux.routes[0].id=auth",
                "spring.cloud.gateway.server.webflux.routes[0].uri=forward:/echo",
                "spring.cloud.gateway.server.webflux.routes[0].predicates[0]=Path=/api/auth/**",
                "spring.cloud.gateway.server.webflux.routes[1].id=route",
                "spring.cloud.gateway.server.webflux.routes[1].uri=forward:/echo",
                "spring.cloud.gateway.server.webflux.routes[1].predicates[0]=Path=/api/route/**",
                "spring.cloud.gateway.server.webflux.routes[2].id=trip",
                "spring.cloud.gateway.server.webflux.routes[2].uri=forward:/echo",
                "spring.cloud.gateway.server.webflux.routes[2].predicates[0]=Path=/api/trip/**"
        })
@AutoConfigureWebTestClient
@Import(GatewaySecurityTest.EchoController.class)
class GatewaySecurityTest {

    static final String SECRET = "test-secret-test-secret-test-secret-123";
    static final String ISSUER = "bus-auth-service";

    @Autowired
    WebTestClient client;

    private String token(String secret, String role, Instant issuedAt, Instant expiresAt) {
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        var claims = JwtClaimsSet.builder()
                .issuer(ISSUER).subject("42")
                .issuedAt(issuedAt).expiresAt(expiresAt)
                .claim("role", role).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private String validToken(String role) {
        Instant now = Instant.now();
        return token(SECRET, role, now, now.plusSeconds(600));
    }

    @Test
    void protectedApi_validTokenRightRole_returns200() {
        client.post().uri("/api/trip/anything")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken("OPERATOR"))
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void protectedApi_validTokenWrongRole_returns403() {
        client.post().uri("/api/route/anything")      // chỉ ADMIN
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken("OPERATOR"))
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void protectedApi_noToken_returns401() {
        client.post().uri("/api/trip/anything")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void protectedApi_expiredToken_returns401() {
        Instant now = Instant.now();
        String expired = token(SECRET, "ADMIN", now.minusSeconds(900), now.minusSeconds(600));
        client.post().uri("/api/trip/anything")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void protectedApi_badSignature_returns401() {
        Instant now = Instant.now();
        String forged = token("another-secret-another-secret-12345", "ADMIN", now, now.plusSeconds(600));
        client.post().uri("/api/trip/anything")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + forged)
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void publicEndpoint_noToken_passes() {
        client.post().uri("/api/auth/login")
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void gateway_forwardsUserHeadersFromToken() {
        client.post().uri("/api/trip/anything")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken("OPERATOR"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo("42")
                .jsonPath("$.role").isEqualTo("OPERATOR");
    }

    @Test
    void gateway_overridesSpoofedHeaders() {
        client.post().uri("/api/trip/anything")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken("OPERATOR"))
                .header("X-User-Role", "ADMIN")       // client tự giả
                .header("X-User-Id", "1")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo("42")
                .jsonPath("$.role").isEqualTo("OPERATOR");
    }

    @RestController
    @RequestMapping("/echo")
    static class EchoController {
        @RequestMapping
        Map<String, String> echo(
                @RequestHeader(value = "X-User-Id", required = false) String userId,
                @RequestHeader(value = "X-User-Role", required = false) String role) {
            return Map.of("userId", String.valueOf(userId), "role", String.valueOf(role));
        }
    }
}