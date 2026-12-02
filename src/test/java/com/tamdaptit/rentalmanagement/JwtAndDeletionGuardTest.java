package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.auth.service.impl.JwtTokenServiceImpl;
import com.tamdaptit.rentalmanagement.identity.entity.Permission;
import com.tamdaptit.rentalmanagement.identity.entity.Role;
import com.tamdaptit.rentalmanagement.identity.entity.RolePermission;
import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.entity.UserRole;
import com.tamdaptit.rentalmanagement.identity.entity.enums.RoleCode;
import com.tamdaptit.rentalmanagement.identity.service.impl.UserDeletionGuardImpl;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.INVALID_REQUEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class JwtAndDeletionGuardTest {
    private static final String LOCAL_TEST_SECRET = "local-test-key-".repeat(5);
    private final JwtTokenServiceImpl jwt = new JwtTokenServiceImpl(LOCAL_TEST_SECRET, "test-issuer", 60_000, 300_000);

    @Test
    void accessAndRefreshTokensCarryIdentityAndDistinctClaims() {
        var permission = RolePermission.builder().permission(Permission.builder().code("REPORT_READ").build()).build();
        var role = Role.builder().code(RoleCode.ADMIN).rolePermissions(Set.of(permission)).build();
        var user = User.builder().id("user").authVersion(4)
                .userRoles(Set.of(UserRole.builder().role(role).build())).build();

        String access = jwt.generateAccessToken(user);
        String refresh = jwt.generateRefreshToken(user);
        var claims = jwt.validateToken(access);

        assertThat(jwt.getUserId(access)).isEqualTo("user");
        assertThat(claims.get("authVersion", Integer.class)).isEqualTo(4);
        assertThat(jwt.getAuthorities(claims)).containsExactly("ROLE_ADMIN", "REPORT_READ");
        assertThat(jwt.isAccessToken(access)).isTrue();
        assertThat(jwt.isRefreshToken(access)).isFalse();
        assertThat(jwt.isRefreshToken(refresh)).isTrue();
        assertThat(jwt.getAuthorities(jwt.validateToken(refresh))).isEmpty();
        assertThat(jwt.getAccessTokenExpiresAt()).isAfter(LocalDateTime.now());
    }

    @Test
    void tokenClassificationRejectsWrongIssuerAndMalformedInput() {
        var other = new JwtTokenServiceImpl(LOCAL_TEST_SECRET, "other-issuer", 60_000, 300_000);
        String access = other.generateAccessToken(User.builder().id("user").build());

        assertThat(jwt.isAccessToken(access)).isFalse();
        assertThat(jwt.isRefreshToken("invalid-token")).isFalse();
    }

    @Test
    void jwtConfigurationRejectsBlankAndShortKeys() {
        assertError(INVALID_REQUEST, () -> new JwtTokenServiceImpl("", "issuer", 60_000, 300_000));
        var shortKey = new JwtTokenServiceImpl("short", "issuer", 60_000, 300_000);
        assertError(INVALID_REQUEST, () -> shortKey.generateRefreshToken(User.builder().id("user").build()));
    }

    @Test
    void authorityExtractionIgnoresMissingRolesAndAllowsRolesWithoutPermissions() {
        var incomplete = UserRole.builder().build();
        var role = Role.builder().code(RoleCode.TENANT).rolePermissions(null).build();
        var user = User.builder().userRoles(Set.of(incomplete, UserRole.builder().role(role).build())).build();

        assertThat(jwt.buildAuthorities(user)).containsExactly("ROLE_TENANT");
    }

    @Test
    void deletionGuardStopsAtFirstBusinessReference() {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("KEY_COLUMN_USAGE"))).thenReturn(List.of(
                Map.of("TABLE_NAME", "orders", "COLUMN_NAME", "owner_id"),
                Map.of("TABLE_NAME", "reports", "COLUMN_NAME", "reporter_id")));
        when(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM `orders` WHERE `owner_id` = ?)",
                Integer.class, "user")).thenReturn(1);

        assertThat(new UserDeletionGuardImpl(jdbc).hasReferences("user")).isTrue();
        verify(jdbc, never()).queryForObject(contains("`reports`"), eq(Integer.class), eq("user"));
    }

    @Test
    void deletionGuardAllowsAccountWhenBusinessReferenceQueriesAreEmpty() {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("KEY_COLUMN_USAGE"))).thenReturn(List.of(
                Map.of("TABLE_NAME", "orders", "COLUMN_NAME", "owner_id")));
        when(jdbc.queryForObject(contains("`orders`"), eq(Integer.class), eq("user"))).thenReturn(0);

        assertThat(new UserDeletionGuardImpl(jdbc).hasReferences("user")).isFalse();
    }
}
