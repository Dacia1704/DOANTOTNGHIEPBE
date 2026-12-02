package com.tamdaptit.rentalmanagement.identity.service.impl;

import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.tamdaptit.rentalmanagement.auth.repository.RefreshTokenRepository;
import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.common.exception.AppException;
import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import com.tamdaptit.rentalmanagement.identity.dto.request.ChangePasswordRequest;
import com.tamdaptit.rentalmanagement.identity.dto.request.CreateUserRequest;
import com.tamdaptit.rentalmanagement.identity.dto.request.UpdateProfileRequest;
import com.tamdaptit.rentalmanagement.identity.dto.request.UpdateUserRequest;
import com.tamdaptit.rentalmanagement.identity.dto.response.UserOverviewResponse;
import com.tamdaptit.rentalmanagement.identity.dto.response.UserResponse;
import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.entity.UserRole;
import com.tamdaptit.rentalmanagement.identity.entity.enums.RoleCode;
import com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus;
import com.tamdaptit.rentalmanagement.identity.repository.RoleRepository;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.identity.repository.UserRoleRepository;
import com.tamdaptit.rentalmanagement.identity.service.UserDeletionGuard;
import com.tamdaptit.rentalmanagement.identity.service.UserService;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService.StoredImage;
import com.tamdaptit.rentalmanagement.storage.service.StorageFolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
@Slf4j
public class UserServiceImpl implements UserService {
    private final UserRepository users;
    private final RoleRepository roles;
    private final UserRoleRepository userRoles;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder encoder;
    private final FileStorageService images;
    private final UserDeletionGuard deletionGuard;
    private final JdbcTemplate jdbc;

    @Override
    public UserResponse get(String id) {
        return UserResponse.from(find(id));
    }

    @Override
    public UserOverviewResponse overview(String id) {
        find(id);
        var agreements = jdbc.query(
            """
            SELECT a.id, a.agreement_code, r.room_number, p.name AS property_name,
                   CASE WHEN a.tenant_id = ? THEN 'TENANT' ELSE 'LANDLORD' END AS role_in_agreement,
                   CASE WHEN a.tenant_id = ? THEN a.landlord_id ELSE a.tenant_id END AS counterparty_id,
                   CASE WHEN a.tenant_id = ? THEN l.full_name ELSE t.full_name END AS counterparty_name,
                   a.price, a.start_date, a.end_date, a.status
            FROM rental_agreements a
            JOIN rooms r ON r.id = a.room_id
            JOIN properties p ON p.id = r.property_id
            JOIN users t ON t.id = a.tenant_id
            JOIN users l ON l.id = a.landlord_id
            WHERE a.tenant_id = ? OR a.landlord_id = ?
            ORDER BY a.created_at DESC
            LIMIT 15
            """,
            (rs, n) -> {
                Date start = rs.getDate("start_date");
                Date end = rs.getDate("end_date");
                return new UserOverviewResponse.AgreementSummary(
                    rs.getString("id"),
                    rs.getString("agreement_code"),
                    rs.getString("room_number"),
                    rs.getString("property_name"),
                    rs.getString("role_in_agreement"),
                    rs.getString("counterparty_id"),
                    rs.getString("counterparty_name"),
                    rs.getBigDecimal("price"),
                    start == null ? null : start.toLocalDate(),
                    end == null ? null : end.toLocalDate(),
                    rs.getString("status")
                );
            },
            id, id, id, id, id
        );

        var listings = jdbc.query(
            """
            SELECT l.id, l.title, p.name AS property_name, l.status, l.created_at
            FROM listings l
            JOIN properties p ON p.id = l.property_id
            WHERE p.landlord_id = ?
            ORDER BY l.created_at DESC
            LIMIT 15
            """,
            (rs, n) -> {
                Timestamp ts = rs.getTimestamp("created_at");
                return new UserOverviewResponse.ListingSummary(
                    rs.getString("id"),
                    rs.getString("title"),
                    rs.getString("property_name"),
                    rs.getString("status"),
                    ts == null ? null : ts.toLocalDateTime()
                );
            },
            id
        );

        var reviewItems = jdbc.query(
            """
            SELECT id, target_type, reviewer_id, reviewer_name, rating, comment, is_hidden, created_at
            FROM (
                SELECT lr.id, 'LANDLORD' AS target_type, lr.tenant_id AS reviewer_id, u.full_name AS reviewer_name,
                       lr.rating, lr.comment, lr.is_hidden, lr.created_at
                FROM landlord_reviews lr
                JOIN users u ON u.id = lr.tenant_id
                WHERE lr.landlord_id = ?
                UNION ALL
                SELECT tr.id, 'TENANT' AS target_type, tr.landlord_id AS reviewer_id, u.full_name AS reviewer_name,
                       tr.rating, tr.comment, tr.is_hidden, tr.created_at
                FROM tenant_reviews tr
                JOIN users u ON u.id = tr.landlord_id
                WHERE tr.tenant_id = ?
            ) all_reviews
            ORDER BY created_at DESC
            LIMIT 15
            """,
            (rs, n) -> {
                Timestamp ts = rs.getTimestamp("created_at");
                return new UserOverviewResponse.ReviewItem(
                    rs.getString("id"),
                    rs.getString("target_type"),
                    rs.getString("reviewer_id"),
                    rs.getString("reviewer_name"),
                    rs.getInt("rating"),
                    rs.getString("comment"),
                    rs.getBoolean("is_hidden"),
                    ts == null ? null : ts.toLocalDateTime()
                );
            },
            id, id
        );
        double avgRating = reviewItems.stream()
            .mapToInt(UserOverviewResponse.ReviewItem::rating)
            .average()
            .orElse(0.0);

        var reports = jdbc.query(
            """
            SELECT r.id,
                   CASE WHEN r.landlord_id = ? THEN 'REPORTED' ELSE 'REPORTER' END AS role_in_report,
                   r.reason_code, r.status, r.warning_level, r.created_at
            FROM reports r
            WHERE r.landlord_id = ? OR r.tenant_id = ?
            ORDER BY r.created_at DESC
            LIMIT 10
            """,
            (rs, n) -> {
                Timestamp ts = rs.getTimestamp("created_at");
                return new UserOverviewResponse.ReportSummary(
                    rs.getString("id"),
                    rs.getString("role_in_report"),
                    rs.getString("reason_code"),
                    rs.getString("status"),
                    rs.getInt("warning_level"),
                    ts == null ? null : ts.toLocalDateTime()
                );
            },
            id, id, id
        );

        return new UserOverviewResponse(
            agreements,
            listings,
            new UserOverviewResponse.ReviewOverview(
                Math.round(avgRating * 10.0) / 10.0,
                reviewItems.size(),
                reviewItems
            ),
            reports
        );
    }

    @Override
    public PageResponse<UserResponse> list(
        String q,
        UserStatus status,
        int page,
        int size
    ) {
        if (page < 0 || size < 1 || size > 100 || (q != null && q.length() > 100)) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "page >= 0, size 1..100, q <= 100 ký tự");
        }

        Specification<User> filter = (root, query, cb) -> cb.conjunction();
        if (status != null) {
            filter = filter.and((root, query, cb) -> cb.equal(root.get("status"), status));
        }

        if (q != null && !q.isBlank()) {
            String term = "%" + q.trim()
                .toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
            filter = filter.and(
                (root, query, cb) -> cb.or(
                    cb.like(cb.lower(root.get("fullName")), term, '\\'),
                    cb.like(cb.lower(root.get("email")), term, '\\'),
                    cb.like(root.get("phone"), term, '\\')
                )
            );
        }

        var result = users
            .findAll(filter, PageRequest.of(page, size, Sort.by("createdAt").descending().and(Sort.by("id"))));
        return PageResponse.<UserResponse>builder()
            .currentPage(page)
            .pageSize(size)
            .totalPages(result.getTotalPages())
            .totalElements(result.getTotalElements())
            .data(result.getContent().stream().map(UserResponse::from).toList())
            .build();
    }

    @Transactional
    @Override
    public UserResponse create(CreateUserRequest request) {
        checkPasswordLength(request.password());
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        unique(email, request.phone(), request.citizenId(), "");
        var role = roles.findByCode(request.roleCode()).orElseThrow(() -> new AppException(ErrorCode.ROLE_NOT_FOUND));
        var user = users.saveAndFlush(
            User.builder()
                .email(email)
                .fullName(request.fullName().trim())
                .phone(optional(request.phone()))
                .citizenId(optional(request.citizenId()))
                .password(encoder.encode(request.password()))
                .status(UserStatus.ACTIVE)
                .build()
        );
        var link = userRoles.save(UserRole.builder().user(user).role(role).build());
        user.getUserRoles().add(link);
        return UserResponse.from(user);
    }

    @Transactional
    @Override
    public UserResponse updateProfile(String id, UpdateProfileRequest request) {
        var user = locked(id);
        profile(user, request.fullName(), request.phone(), request.citizenId());
        return UserResponse.from(users.saveAndFlush(user));
    }

    @Transactional
    @Override
    public UserResponse update(String id, UpdateUserRequest request) {
        var user = locked(id);
        if (request.status() != null && request.status() != UserStatus.ACTIVE && isAdmin(user)) {
            throw new AppException(ErrorCode.PROTECTED_ADMIN);
        }

        boolean invalidate = false;
        if (request.email() != null) {
            String email = request.email().trim().toLowerCase(Locale.ROOT);
            unique(email, null, null, id);
            if (!email.equals(user.getEmail())) {
                user.setEmail(email);
                user.setEmailVerifiedAt(null);
                invalidate = true;
            }
        }

        if (request.status() != null && request.status() != user.getStatus()) {
            user.setStatus(request.status());
            invalidate = true;
        }

        profile(user, request.fullName(), request.phone(), request.citizenId());
        if (invalidate) {
            invalidate(user);
        }

        return UserResponse.from(users.saveAndFlush(user));
    }

    @Transactional
    @Override
    public void changePassword(String id, ChangePasswordRequest request) {
        var user = locked(id);
        if (!encoder.matches(request.currentPassword(), user.getPassword())) {
            throw new AppException(ErrorCode.CURRENT_PASSWORD_INCORRECT);
        }

        if (!request.newPassword().equals(request.confirmPassword())) {
            throw new AppException(ErrorCode.PASSWORD_CONFIRMATION_MISMATCH);
        }

        checkPasswordLength(request.newPassword());
        if (encoder.matches(request.newPassword(), user.getPassword())) {
            throw new AppException(ErrorCode.PASSWORD_UNCHANGED);
        }

        user.setPassword(encoder.encode(request.newPassword()));
        invalidate(user);
        users.saveAndFlush(user);
    }

    @Transactional
    @Override
    public UserResponse updateAvatar(String id, MultipartFile file) {
        var user = locked(id);
        String oldId = user.getAvatarPublicId();
        StoredImage uploaded = images.upload(StorageFolder.forUser(id), file);
        cleanupOnCompletion(oldId, uploaded.publicId());
        user.setAvatarUrl(uploaded.url());
        user.setAvatarPublicId(uploaded.publicId());
        return UserResponse.from(users.saveAndFlush(user));
    }

    @Transactional
    @Override
    public UserResponse deleteAvatar(String id) {
        var user = locked(id);
        cleanupOnCompletion(user.getAvatarPublicId(), null);
        user.setAvatarUrl(null);
        user.setAvatarPublicId(null);
        return UserResponse.from(users.saveAndFlush(user));
    }

    @Transactional
    @Override
    public void delete(String id) {
        var user = locked(id);
        if (isAdmin(user)) {
            throw new AppException(ErrorCode.PROTECTED_ADMIN);
        }

        if (deletionGuard.hasReferences(id)) {
            throw new AppException(ErrorCode.USER_IN_USE);
        }

        userRoles.deleteAllByUser_Id(id);
        refreshTokens.deleteAllByUser_Id(id);
        cleanupOnCompletion(user.getAvatarPublicId(), null);
        users.delete(user);
        users.flush();
    }

    private void profile(
        User user,
        String name,
        String phone,
        String citizenId
    ) {
        unique(null, phone, citizenId, user.getId());
        if (name != null) {
            user.setFullName(name.trim());
        }

        if (phone != null && !Objects.equals(optional(phone), user.getPhone())) {
            user.setPhone(optional(phone));
            user.setPhoneVerifiedAt(null);
        }

        if (citizenId != null) {
            user.setCitizenId(optional(citizenId));
        }
    }

    private void unique(
        String email,
        String phone,
        String citizenId,
        String id
    ) {
        if (email != null && users.existsByEmailIgnoreCaseAndIdNot(email, id)) {
            throw new AppException(ErrorCode.EMAIL_ALREADY_EXISTS);
        }

        if (optional(phone) != null && users.existsByPhoneAndIdNot(phone, id)) {
            throw new AppException(ErrorCode.PHONE_ALREADY_EXISTS);
        }

        if (optional(citizenId) != null && users.existsByCitizenIdAndIdNot(citizenId.trim(), id)) {
            throw new AppException(ErrorCode.CITIZEN_ID_ALREADY_EXISTS);
        }
    }

    private String optional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private User find(String id) {
        return users.findById(id).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
    }

    private User locked(String id) {
        return users.findByIdForUpdate(id).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
    }

    private boolean isAdmin(User user) {
        return user.getUserRoles().stream().anyMatch(ur -> ur.getRole().getCode() == RoleCode.ADMIN);
    }

    private void invalidate(User user) {
        user.setAuthVersion(user.getAuthVersion() + 1);
        refreshTokens.revokeAllByUserId(user.getId());
    }

    private void checkPasswordLength(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Mật khẩu không được vượt quá 72 byte UTF-8");
        }
    }

    private void cleanupOnCompletion(String oldId, String newId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED && status != STATUS_ROLLED_BACK) {
                    log.warn("Ket qua giao dich avatar khong ro; giu ca hai tai nguyen de doi soat");
                    return;
                }

                // Commit thi xoa anh cu, rollback thi xoa anh vua tai len.
                String target = status == STATUS_COMMITTED ? oldId : newId;
                if (target != null && !target.isBlank()) {
                    try {
                        images.delete(target);
                    } catch (RuntimeException ex) {
                        log.warn("Xoa anh that bai, thu lai sau voi public_id={}", target);
                    }
                }
            }
        });
    }
}
