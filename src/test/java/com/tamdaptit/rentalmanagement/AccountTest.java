package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.auth.dto.request.*;
import com.tamdaptit.rentalmanagement.auth.entity.enums.OtpPurpose;
import com.tamdaptit.rentalmanagement.auth.entity.RefreshToken;
import com.tamdaptit.rentalmanagement.auth.mapper.AuthMapper;
import com.tamdaptit.rentalmanagement.auth.service.JwtTokenService;
import com.tamdaptit.rentalmanagement.auth.repository.RefreshTokenRepository;
import com.tamdaptit.rentalmanagement.auth.service.OtpService;
import com.tamdaptit.rentalmanagement.common.service.EmailService;
import com.tamdaptit.rentalmanagement.auth.service.impl.AuthServiceImpl;
import com.tamdaptit.rentalmanagement.identity.dto.request.*;
import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.entity.Role;
import com.tamdaptit.rentalmanagement.identity.entity.UserRole;
import com.tamdaptit.rentalmanagement.identity.entity.enums.RoleCode;
import com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus;
import com.tamdaptit.rentalmanagement.identity.repository.RoleRepository;
import com.tamdaptit.rentalmanagement.identity.repository.UserRoleRepository;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.identity.service.UserDeletionGuard;
import com.tamdaptit.rentalmanagement.identity.service.impl.UserServiceImpl;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.mockito.ArgumentCaptor;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Root;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import io.jsonwebtoken.Claims;

import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AccountTest {
    @Mock UserRepository users;
    @Mock RefreshTokenRepository tokens;
    @Mock JwtTokenService jwt;
    @Mock AuthMapper authMapper;
    @Mock RoleRepository roles;
    @Mock UserRoleRepository userRoles;
    @Mock PasswordEncoder encoder;
    @Mock UserDeletionGuard guard;
    @Mock FileStorageService images;
    @Mock OtpService otp;
    @Mock EmailService email;
    @InjectMocks UserServiceImpl profiles;
    @InjectMocks AuthServiceImpl auth;

    @Test
    void missingProfileReturnsDomainError() {
        assertError(USER_NOT_FOUND, () -> profiles.get("missing"));
    }

    @Test
    void trimsProfileNameAndClearsPhoneVerificationWhenPhoneIsRemoved() {
        var user = User.builder().id("user").phone("0901234567").citizenId("123")
                .phoneVerifiedAt(LocalDateTime.of(2026, 1, 1, 0, 0)).build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        when(users.saveAndFlush(user)).thenReturn(user);

        var result = profiles.updateProfile("user", new UpdateProfileRequest("  New Name  ", "", null));

        assertThat(result.fullName()).isEqualTo("New Name");
        assertThat(result.phone()).isNull();
        assertThat(result.phoneVerifiedAt()).isNull();
        assertThat(result.citizenId()).isEqualTo("123");
    }

    @Test
    void rejectsIncorrectCurrentPasswordWithoutSaving() {
        var user = User.builder().id("user").password("encoded").build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));

        assertError(CURRENT_PASSWORD_INCORRECT, () -> profiles.changePassword(
                "user", new ChangePasswordRequest("wrong", "new-password", "new-password")));
        verify(encoder).matches("wrong", "encoded");
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void preventsDeletionOfReferencedUser() {
        var user = User.builder().id("user").build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        when(guard.hasReferences("user")).thenReturn(true);

        assertError(USER_IN_USE, () -> profiles.delete("user"));
        verify(users, never()).delete(user);
    }

    @Test
    void changingPasswordUpdatesHashAndRevokesSessions() {
        var user = User.builder().id("user").password("old-hash").authVersion(3).build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        when(encoder.matches("old-password", "old-hash")).thenReturn(true);
        when(encoder.encode("new-password")).thenReturn("new-hash");

        profiles.changePassword("user", new ChangePasswordRequest("old-password", "new-password", "new-password"));

        assertThat(user.getPassword()).isEqualTo("new-hash");
        assertThat(user.getAuthVersion()).isEqualTo(4);
        verify(tokens).revokeAllByUserId("user");
        verify(users).saveAndFlush(user);
    }

    @Test
    void unknownLoginUsesNormalizedEmailAndGenericError() {
        assertError(INVALID_CREDENTIALS, () -> auth.login(new LoginRequest(" User@Example.test ", "password")));
        verify(users).findByEmailWithRolesAndPermissions("user@example.test");
        verifyNoInteractions(encoder);
    }

    @Test
    void loginRequiresEmailVerificationAfterCheckingPassword() {
        var user = User.builder().id("user").email("user@example.test").password("hash").build();
        when(users.findByEmailWithRolesAndPermissions(user.getEmail())).thenReturn(Optional.of(user));
        when(encoder.matches("wrong", "hash")).thenReturn(false);
        when(encoder.matches("password", "hash")).thenReturn(true);

        assertError(INVALID_CREDENTIALS, () -> auth.login(new LoginRequest(user.getEmail(), "wrong")));
        assertError(EMAIL_NOT_VERIFIED, () -> auth.login(new LoginRequest(user.getEmail(), "password")));
        verifyNoInteractions(jwt, tokens);

        when(users.findByEmailForUpdate(user.getEmail())).thenReturn(Optional.of(user));
        doThrow(new com.tamdaptit.rentalmanagement.common.exception.AppException(OTP_INVALID))
                .when(otp).verify(user.getEmail(), "000000", OtpPurpose.EMAIL_VERIFY);
        assertError(OTP_INVALID, () -> auth.verifyEmail(new VerifyEmailRequest(user.getEmail(), "000000")));
        assertThat(user.getEmailVerifiedAt()).isNull();

        doNothing().when(otp).verify(user.getEmail(), "123456", OtpPurpose.EMAIL_VERIFY);
        auth.verifyEmail(new VerifyEmailRequest(user.getEmail(), "123456"));
        when(jwt.generateAccessToken(user)).thenReturn("access");
        when(jwt.generateRefreshToken(user)).thenReturn("refresh");
        auth.login(new LoginRequest(user.getEmail(), "password"));

        verify(jwt).generateAccessToken(user);
        verify(tokens).save(argThat(token -> hash("refresh").equals(token.getToken())));
    }

    @Test
    void passwordRecoveryForUnknownEmailDoesNotSendOtp() {
        auth.forgotPassword(new ForgotPasswordRequest(" Unknown@Example.test "));

        verify(otp).checkCooldown("unknown@example.test", OtpPurpose.FORGOT_PASSWORD);
        verifyNoMoreInteractions(otp);
        verifyNoInteractions(email);
    }

    @Test
    void resetPasswordAfterOtpVerificationInvalidatesExistingTokens() {
        var user = User.builder().id("user").password("old-hash").authVersion(2).build();
        when(users.findByEmailIgnoreCase("user@example.test")).thenReturn(Optional.of(user));
        when(encoder.encode("new-password")).thenReturn("new-hash");

        auth.resetPassword(new ResetPasswordRequest(" User@Example.test ", "123456",
                "new-password", "new-password"));

        var calls = inOrder(otp, users);
        calls.verify(otp).verify("user@example.test", "123456", OtpPurpose.FORGOT_PASSWORD);
        calls.verify(users).save(user);
        assertThat(user.getPassword()).isEqualTo("new-hash");
        assertThat(user.getAuthVersion()).isEqualTo(3);
    }

    @Test
    void mismatchedResetConfirmationLeavesOtpUnused() {
        assertError(PASSWORD_CONFIRMATION_MISMATCH, () -> auth.resetPassword(
                new ResetPasswordRequest("user@example.test", "123456", "new-password", "different")));
        verifyNoInteractions(users, otp, encoder);
    }

    @Test
    void verifiesEmailAfterCheckingOtp() {
        var user = User.builder().id("user").email("user@example.test").authVersion(3).build();
        when(users.findByEmailForUpdate("user@example.test")).thenReturn(Optional.of(user));

        auth.verifyEmail(new VerifyEmailRequest("user@example.test", "123456"));

        var calls = inOrder(otp, users);
        calls.verify(otp).verify("user@example.test", "123456", OtpPurpose.EMAIL_VERIFY);
        calls.verify(users).save(user);
        assertThat(user.getEmailVerifiedAt()).isNotNull();
        assertThat(user.getAuthVersion()).isEqualTo(4);
    }

    @Test
    void verifiedEmailCannotBeVerifiedAgain() {
        var user = User.builder().id("user").emailVerifiedAt(LocalDateTime.of(2026, 1, 1, 0, 0)).build();
        when(users.findByEmailForUpdate("user@example.test")).thenReturn(Optional.of(user));

        assertError(EMAIL_ALREADY_VERIFIED, () -> auth.verifyEmail(
                new VerifyEmailRequest("user@example.test", "123456")));
        verifyNoInteractions(otp);
        verify(users, never()).save(any());
    }

    @Test
    void resendUsesStoredEmailForOtpAndDelivery() {
        var user = User.builder().email("user@example.test").build();
        when(users.findByEmailForUpdate("usér@example.test")).thenReturn(Optional.of(user));
        when(otp.generateAndSave(user.getEmail(), OtpPurpose.EMAIL_VERIFY)).thenReturn("123456");

        auth.sendVerifyEmail(new SendVerifyEmailRequest("usér@example.test"));

        var calls = inOrder(otp, email);
        calls.verify(otp).checkCooldown(user.getEmail(), OtpPurpose.EMAIL_VERIFY);
        calls.verify(otp).generateAndSave(user.getEmail(), OtpPurpose.EMAIL_VERIFY);
        calls.verify(email).sendOtpEmail(user.getEmail(), "123456", OtpPurpose.EMAIL_VERIFY);
    }

    @ParameterizedTest
    @CsvSource({"0,old-avatar", "1,new-avatar"})
    void replacingAvatarCleansUpCorrectAssetAfterTransaction(int status, String deletedAsset) {
        var user = avatarOwner();
        var file = new MockMultipartFile("avatar", "photo.png", "image/png", new byte[]{1});
        when(images.upload("avatars/user", file)).thenReturn(
                new FileStorageService.StoredImage("https://example.test/new.png", "new-avatar"));
        TransactionSynchronizationManager.initSynchronization();
        try {
            var result = profiles.updateAvatar("user", file);

            assertThat(result.avatarUrl()).isEqualTo("https://example.test/new.png");
            assertThat(user.getAvatarPublicId()).isEqualTo("new-avatar");
            verify(images, never()).delete(anyString());
            TransactionSynchronizationManager.getSynchronizations().forEach(callback -> callback.afterCompletion(status));
            verify(images).delete(deletedAsset);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void deletingAvatarClearsProfileFieldsAndDeletesAssetAfterCommit() {
        var user = avatarOwner();
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(profiles.deleteAvatar("user").avatarUrl()).isNull();
            assertThat(user.getAvatarPublicId()).isNull();
            verifyNoInteractions(images);
            TransactionSynchronizationManager.getSynchronizations().forEach(
                    callback -> callback.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            verify(images).delete("old-avatar");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void adminCreatedAccountStoresNormalizedProfileAndAssignedRole() {
        var role = Role.builder().code(RoleCode.LANDLORD).build();
        when(roles.findByCode(RoleCode.LANDLORD)).thenReturn(Optional.of(role));
        when(encoder.encode("password")).thenReturn("hash");
        when(users.saveAndFlush(any(User.class))).thenAnswer(call -> call.getArgument(0));
        when(userRoles.save(any(UserRole.class))).thenAnswer(call -> call.getArgument(0));

        var result = profiles.create(new CreateUserRequest(" User@Example.test ", "password", " User ",
                null, "", RoleCode.LANDLORD));

        assertThat(result.email()).isEqualTo("user@example.test");
        assertThat(result.fullName()).isEqualTo("User");
        assertThat(result.roles()).containsExactly(RoleCode.LANDLORD);
        assertThat(result.status()).isEqualTo(UserStatus.ACTIVE);
        verify(users).saveAndFlush(argThat(user -> "hash".equals(user.getPassword())));
    }

    @Test
    void changingEmailAndStatusRevokesSessionsOnceAndClearsVerification() {
        var user = User.builder().id("user").email("old@example.test").authVersion(2)
                .emailVerifiedAt(LocalDateTime.of(2026, 1, 1, 0, 0)).build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        when(users.saveAndFlush(user)).thenReturn(user);

        var result = profiles.update("user",
                new UpdateUserRequest(" New@Example.test ", null, null, null, UserStatus.BLOCKED));

        assertThat(result.email()).isEqualTo("new@example.test");
        assertThat(result.emailVerifiedAt()).isNull();
        assertThat(result.status()).isEqualTo(UserStatus.BLOCKED);
        assertThat(user.getAuthVersion()).isEqualTo(3);
        verify(tokens).revokeAllByUserId("user");
    }

    @Test
    void adminAccountCannotBeBlocked() {
        var user = User.builder().id("admin").userRoles(Set.of(
                UserRole.builder().role(Role.builder().code(RoleCode.ADMIN).build()).build())).build();
        when(users.findByIdForUpdate("admin")).thenReturn(Optional.of(user));

        assertError(PROTECTED_ADMIN, () -> profiles.update("admin",
                new UpdateUserRequest(null, null, null, null, UserStatus.BLOCKED)));

        assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
        verify(users, never()).saveAndFlush(any());
        verifyNoInteractions(tokens);
    }

    @Test
    void accountSearchFiltersStatusAndEscapesLiteralLikeWildcards() {
        var page = PageRequest.of(0, 10, Sort.by("createdAt").descending().and(Sort.by("id")));
        ArgumentCaptor<Specification<User>> filter = ArgumentCaptor.captor();
        when(users.findAll(filter.capture(), eq(page))).thenReturn(Page.empty(page));

        assertThat(profiles.list("  A%_B  ", UserStatus.ACTIVE, 0, 10).getData()).isEmpty();

        Root<User> root = mock(Root.class, RETURNS_DEEP_STUBS);
        CriteriaBuilder criteria = mock(CriteriaBuilder.class, RETURNS_DEEP_STUBS);
        filter.getValue().toPredicate(root, null, criteria);
        var lowerName = criteria.lower(root.get("fullName"));
        var lowerEmail = criteria.lower(root.get("email"));
        var statusPath = root.get("status");
        var phonePath = root.<String>get("phone");
        verify(criteria).equal(statusPath, UserStatus.ACTIVE);
        verify(criteria).like(lowerName, "%a\\%\\_b%", '\\');
        verify(criteria).like(lowerEmail, "%a\\%\\_b%", '\\');
        verify(criteria).like(phonePath, "%a\\%\\_b%", '\\');
    }

    @Test
    void accountListingRejectsInvalidPageBeforeQuerying() {
        assertError(INVALID_REQUEST, () -> profiles.list(null, null, -1, 10));
        assertError(INVALID_REQUEST, () -> profiles.list(null, null, 0, 101));
        verifyNoInteractions(users);
    }

    @Test
    void accountWithoutReferencesCanBeDeletedWithItsSessionsAndRoles() {
        var user = User.builder().id("user").build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        TransactionSynchronizationManager.initSynchronization();
        try {
            profiles.delete("user");
            var calls = inOrder(userRoles, tokens, users);
            calls.verify(userRoles).deleteAllByUser_Id("user");
            calls.verify(tokens).deleteAllByUser_Id("user");
            calls.verify(users).delete(user);
            calls.verify(users).flush();
            TransactionSynchronizationManager.getSynchronizations().forEach(
                    callback -> callback.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            verifyNoInteractions(images);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void passwordChangeRejectsOversizedUtf8AndUnchangedPassword() {
        var user = User.builder().id("user").password("hash").build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        when(encoder.matches("current-password", "hash")).thenReturn(true);
        var oversized = "\u00E9".repeat(37);

        assertError(INVALID_REQUEST, () -> profiles.changePassword("user",
                new ChangePasswordRequest("current-password", oversized, oversized)));
        assertError(PASSWORD_UNCHANGED, () -> profiles.changePassword("user",
                new ChangePasswordRequest("current-password", "current-password", "current-password")));
        assertError(PASSWORD_CONFIRMATION_MISMATCH, () -> profiles.changePassword("user",
                new ChangePasswordRequest("current-password", "new-password", "different")));
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void accountChangesCheckIdentityAndRoleBeforeWriting() {
        assertError(USER_NOT_FOUND, () -> profiles.updateProfile("missing", new UpdateProfileRequest(null, null, null)));
        assertError(ROLE_NOT_FOUND, () -> profiles.create(new CreateUserRequest("user@example.test", "password",
                "User", null, null, RoleCode.TENANT)));
        verify(users, never()).saveAndFlush(any());
    }

    private User avatarOwner() {
        var user = User.builder().id("user").avatarPublicId("old-avatar")
                .avatarUrl("https://example.test/old.png").build();
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        when(users.saveAndFlush(user)).thenReturn(user);
        return user;
    }

    @Test
    void registerRejectsDuplicateNormalizedEmail() {
        when(users.existsByEmailIgnoreCase("user@example.test")).thenReturn(true);

        assertError(EMAIL_ALREADY_EXISTS, () -> auth.register(registration(RoleCode.TENANT)));

        verify(users, never()).save(any());
        verifyNoInteractions(roles, tokens);
    }

    @Test
    void publicRegistrationCannotAssignAdminRole() {
        assertError(INVALID_REGISTER_ROLE, () -> auth.register(registration(RoleCode.ADMIN)));

        verify(users, never()).save(any());
        verifyNoInteractions(roles, tokens, userRoles);
    }

    @Test
    void registrationAssignsRoleAndSendsOtpAfterCommitWithoutIssuingTokens() {
        var role = Role.builder().code(RoleCode.TENANT).build();
        when(roles.findByCode(RoleCode.TENANT)).thenReturn(Optional.of(role));
        when(users.save(any(User.class))).thenAnswer(call -> {
            User saved = call.getArgument(0);
            saved.setId("new-user");
            return saved;
        });
        when(encoder.encode("password")).thenReturn("hash");
        when(otp.generateAndSave("user@example.test", OtpPurpose.EMAIL_VERIFY)).thenReturn("123456");
        var service = new AuthServiceImpl(users, roles, userRoles, tokens, encoder,
                org.mapstruct.factory.Mappers.getMapper(com.tamdaptit.rentalmanagement.identity.mapper.UserMapper.class),
                new AuthMapper() {}, jwt, otp, email);

        TransactionSynchronizationManager.initSynchronization();
        try {
            var response = service.register(registration(RoleCode.TENANT));
            assertThat(response.emailVerificationRequired()).isTrue();
            assertThat(response.roleCode()).isEqualTo(RoleCode.TENANT);
            verifyNoInteractions(email);
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(userRoles).save(argThat(link -> link.getRole() == role
                && "user@example.test".equals(link.getUser().getEmail())
                && "hash".equals(link.getUser().getPassword())));
        verify(email).sendOtpEmail("user@example.test", "123456", OtpPurpose.EMAIL_VERIFY);
        verify(jwt, never()).generateAccessToken(any());
        verify(jwt, never()).generateRefreshToken(any());
        verifyNoInteractions(tokens);
    }

    @Test
    void unverifiedAccountCannotRotateARefreshToken() {
        var user = User.builder().id("user").build();
        var old = RefreshToken.builder().user(user).expiresAt(LocalDateTime.now().plusDays(1)).build();
        validRefreshClaims();
        when(tokens.findByTokenForUpdate(hash("old-token"))).thenReturn(Optional.of(old));
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));

        assertError(EMAIL_NOT_VERIFIED, () -> auth.refreshToken(new RefreshTokenRequest("old-token")));

        verify(tokens, never()).save(any());
        verify(jwt, never()).generateAccessToken(any());
        verify(jwt, never()).generateRefreshToken(any());
    }

    @Test
    void refreshRotatesStoredTokenAndReturnsNewCredentials() {
        var user = User.builder().id("user").authVersion(3).emailVerifiedAt(LocalDateTime.now()).build();
        var old = RefreshToken.builder().user(user).expiresAt(LocalDateTime.now().plusDays(1)).build();
        var claims = validRefreshClaims();
        when(claims.get("authVersion")).thenReturn(3);
        when(tokens.findByTokenForUpdate(hash("old-token"))).thenReturn(Optional.of(old));
        when(users.findByIdForUpdate("user")).thenReturn(Optional.of(user));
        when(jwt.generateAccessToken(user)).thenReturn("access");
        when(jwt.generateRefreshToken(user)).thenReturn("new-token");
        var expires = LocalDateTime.of(2030, 1, 1, 0, 0);
        when(jwt.getAccessTokenExpiresAt()).thenReturn(expires);
        var response = new com.tamdaptit.rentalmanagement.auth.dto.response.RefreshTokenResponse(
                "access", "new-token", expires);
        when(authMapper.toRefreshTokenResponse("access", "new-token", expires)).thenReturn(response);

        assertThat(auth.refreshToken(new RefreshTokenRequest("old-token"))).isEqualTo(response);

        var writes = inOrder(tokens);
        writes.verify(tokens).save(old);
        writes.verify(tokens).save(argThat(token -> hash("new-token").equals(token.getToken())));
        assertThat(old.getRevoked()).isTrue();
    }

    @Test
    void expiredStoredRefreshTokenIsRevokedWithoutIssuingReplacement() {
        validRefreshClaims();
        var expired = RefreshToken.builder().expiresAt(LocalDateTime.now().minusDays(1)).build();
        when(tokens.findByTokenForUpdate(hash("old-token"))).thenReturn(Optional.of(expired));

        assertError(TOKEN_EXPIRED, () -> auth.refreshToken(new RefreshTokenRequest("old-token")));

        assertThat(expired.getRevoked()).isTrue();
        verify(tokens).save(expired);
        verifyNoInteractions(users, authMapper);
    }

    private Claims validRefreshClaims() {
        var claims = mock(Claims.class);
        when(jwt.validateToken("old-token")).thenReturn(claims);
        when(jwt.isRefreshToken("old-token")).thenReturn(true);
        return claims;
    }

    private String hash(String value) {
        return com.tamdaptit.rentalmanagement.common.util.HashUtils.sha256Hex(value);
    }

    private RegisterRequest registration(RoleCode role) {
        return new RegisterRequest(" User@Example.test ", "0901234567", "password", " User ", null, role);
    }
}
