package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.entity.Role;
import com.tamdaptit.rentalmanagement.identity.entity.RolePermission;
import com.tamdaptit.rentalmanagement.identity.entity.Permission;
import com.tamdaptit.rentalmanagement.identity.entity.UserRole;
import com.tamdaptit.rentalmanagement.identity.entity.enums.RoleCode;
import com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.rental.entity.RentalAgreement;
import com.tamdaptit.rentalmanagement.rental.entity.enums.RentalAgreementStatus;
import com.tamdaptit.rentalmanagement.rental.repository.RentalAgreementRepository;
import com.tamdaptit.rentalmanagement.report.entity.Report;
import com.tamdaptit.rentalmanagement.report.dto.request.ReportResolutionRequest;
import com.tamdaptit.rentalmanagement.report.dto.request.ReportCreateRequest;
import com.tamdaptit.rentalmanagement.listing.entity.Listing;
import com.tamdaptit.rentalmanagement.listing.entity.enums.ListingStatus;
import com.tamdaptit.rentalmanagement.review.repository.RatingCount;
import com.tamdaptit.rentalmanagement.listing.repository.ListingRepository;
import com.tamdaptit.rentalmanagement.property.entity.Property;
import com.tamdaptit.rentalmanagement.report.mapper.ReportMapper;
import com.tamdaptit.rentalmanagement.notification.service.NotificationPublisher;
import com.tamdaptit.rentalmanagement.notification.entity.enums.NotificationType;
import com.tamdaptit.rentalmanagement.report.entity.enums.*;
import com.tamdaptit.rentalmanagement.report.repository.ReportRepository;
import com.tamdaptit.rentalmanagement.report.repository.ReportEvidenceRepository;
import com.tamdaptit.rentalmanagement.report.service.impl.ReportServiceImpl;
import com.tamdaptit.rentalmanagement.review.service.impl.ReviewServiceImpl;
import com.tamdaptit.rentalmanagement.review.service.impl.ListingReviewServiceImpl;
import com.tamdaptit.rentalmanagement.review.service.ListingReviewService.Target;
import com.tamdaptit.rentalmanagement.review.service.ReviewService;
import com.tamdaptit.rentalmanagement.review.dto.response.ReviewSummaryResponse;
import com.tamdaptit.rentalmanagement.review.dto.ListingReviewsResponse.Distribution;
import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.review.entity.TenantReview;
import com.tamdaptit.rentalmanagement.review.repository.RoomReviewRepository;
import com.tamdaptit.rentalmanagement.review.repository.LandlordReviewRepository;
import com.tamdaptit.rentalmanagement.review.repository.TenantReviewRepository;
import com.tamdaptit.rentalmanagement.review.dto.request.ReviewCreateRequest;
import com.tamdaptit.rentalmanagement.review.dto.request.ReviewReplyRequest;
import com.tamdaptit.rentalmanagement.review.dto.request.ReviewVisibilityRequest;
import com.tamdaptit.rentalmanagement.review.dto.response.ReviewResponse;
import com.tamdaptit.rentalmanagement.review.entity.LandlordReview;
import com.tamdaptit.rentalmanagement.review.entity.RoomReview;
import com.tamdaptit.rentalmanagement.review.entity.enums.ReviewType;
import com.tamdaptit.rentalmanagement.review.mapper.ReviewMapper;
import com.tamdaptit.rentalmanagement.moderation.service.ContentModerationService;
import com.tamdaptit.rentalmanagement.community.dto.CommunityDtos.Evaluation;
import com.tamdaptit.rentalmanagement.room.entity.Room;
import com.tamdaptit.rentalmanagement.room.repository.RoomRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mapstruct.factory.Mappers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.util.Optional;
import java.util.List;
import java.util.Map;
import java.math.BigDecimal;
import java.util.Set;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReviewReportTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    @Mock UserRepository users;
    @Mock RentalAgreementRepository agreements;
    @Mock ReportRepository reports;
    @Mock ListingRepository listings;
    @Mock ReportEvidenceRepository evidences;
    @Mock NotificationPublisher notifications;
    @Mock ReportMapper reportMapper;
    @Mock JdbcTemplate jdbc;
    @Mock RoomReviewRepository rooms;
    @Mock LandlordReviewRepository landlords;
    @Mock TenantReviewRepository tenants;
    @Mock RoomRepository rentalRooms;
    @Mock ReviewMapper reviewMapper;
    @Mock ContentModerationService moderation;
    @InjectMocks ReviewServiceImpl reviews;
    @InjectMocks ReportServiceImpl service;

    @Test
    void reviewEligibilityRequiresAnActiveViewer() {
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(
                User.builder().id("viewer").status(UserStatus.INACTIVE).build()));

        assertError(UNAUTHORIZED, () -> reviews.eligibility("viewer", "agreement"));
        verifyNoInteractions(agreements);
    }

    @Test
    void reviewEligibilityRejectsSomeoneOutsideTheAgreement() {
        activeViewer();
        when(agreements.findById("agreement")).thenReturn(Optional.of(RentalAgreement.builder()
                .tenant(User.builder().id("tenant").build())
                .landlord(User.builder().id("landlord").build()).build()));

        assertError(NOT_AGREEMENT_PARTY, () -> reviews.eligibility("viewer", "agreement"));
    }

    @Test
    void eligibleTenantCanReviewRoomAndLandlordAndCannotSeeOtherPartysReviewId() {
        var clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        var date = LocalDate.now(clock);
        var tenant = tenantViewer();
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenant));
        when(agreements.findById("agreement")).thenReturn(Optional.of(RentalAgreement.builder()
                .id("agreement").tenant(tenant).landlord(User.builder().id("landlord").build())
                .status(RentalAgreementStatus.ACTIVE).startDate(date)
                .tenantConfirmedAt(date.atStartOfDay()).landlordConfirmedAt(date.atStartOfDay()).build()));
        when(tenants.findByRentalAgreement_Id("agreement")).thenReturn(Optional.of(
                TenantReview.builder().id("private-review").build()));
        var service = new ReviewServiceImpl(rooms, landlords, tenants, agreements, null, users, null,
                clock, null, null);

        var result = service.eligibility("viewer", "agreement");

        assertThat(result.room().canCreate()).isTrue();
        assertThat(result.landlord().canCreate()).isTrue();
        assertThat(result.tenant().reason()).isEqualTo("NOT_REVIEW_AUTHOR");
        assertThat(result.tenant().reviewId()).isNull();
    }

    @Test
    void reportsRequireATargetTypeForReasonLookup() {
        assertError(INVALID_REQUEST, () -> service.reasons(null));
    }

    @Test
    void rejectsOutOfRangeRatingBeforeLockingRental() {
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenantViewer()));

        assertError(INVALID_RATING, () -> reviews.create("viewer", ReviewType.ROOM,
                new ReviewCreateRequest("agreement", 6, "Comment")));
        verifyNoInteractions(agreements, rentalRooms, rooms);
    }

    @Test
    void eligibleTenantCannotSubmitSecondRoomReviewForSameAgreement() {
        var clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        var date = LocalDate.now(clock);
        var tenant = tenantViewer();
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenant));
        when(agreements.roomId("agreement")).thenReturn(Optional.of("room"));
        when(rentalRooms.findByIdForUpdate("room")).thenReturn(Optional.of(Room.builder().id("room").build()));
        when(agreements.lock("agreement")).thenReturn(Optional.of(RentalAgreement.builder()
                .id("agreement").tenant(tenant).landlord(User.builder().id("landlord").build())
                .status(RentalAgreementStatus.ACTIVE).startDate(date)
                .tenantConfirmedAt(date.atStartOfDay()).landlordConfirmedAt(date.atStartOfDay()).build()));
        when(rooms.findByRentalAgreement_Id("agreement")).thenReturn(Optional.of(
                RoomReview.builder().id("existing-review").build()));
        var service = new ReviewServiceImpl(rooms, landlords, tenants, agreements, null, users, null,
                clock, null, rentalRooms);

        assertError(ROOM_REVIEW_EXISTED, () -> service.create("viewer", ReviewType.ROOM,
                new ReviewCreateRequest("agreement", 5, "Comment")));
        verify(rooms, never()).saveAndFlush(any());
    }

    @Test
    void createsVerifiedReviewButMasksTextFlaggedByModeration() {
        var date = LocalDate.now(CLOCK);
        var tenant = tenantViewer();
        var room = Room.builder().id("room").build();
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenant));
        when(agreements.roomId("agreement")).thenReturn(Optional.of("room"));
        when(rentalRooms.findByIdForUpdate("room")).thenReturn(Optional.of(room));
        when(agreements.lock("agreement")).thenReturn(Optional.of(RentalAgreement.builder()
                .id("agreement").tenant(tenant).landlord(User.builder().id("landlord").build()).room(room)
                .status(RentalAgreementStatus.ACTIVE).startDate(date)
                .tenantConfirmedAt(date.atStartOfDay()).landlordConfirmedAt(date.atStartOfDay()).build()));
        var evaluation = new Evaluation("HIDDEN", "matched rule");
        when(moderation.evaluate("ROOM_REVIEW_TEXT", "Flagged comment")).thenReturn(evaluation);
        when(rooms.saveAndFlush(any(RoomReview.class))).thenAnswer(call -> {
            RoomReview saved = call.getArgument(0);
            saved.setId("new-review");
            assertThat(saved.getComment()).isEqualTo("Flagged comment");
            return saved;
        });
        var service = new ReviewServiceImpl(rooms, landlords, tenants, agreements, null, users,
                Mappers.getMapper(ReviewMapper.class), CLOCK, moderation, rentalRooms);

        var result = service.create("viewer", ReviewType.ROOM,
                new ReviewCreateRequest("agreement", 5, "  Flagged comment  "));

        assertThat(result.id()).isEqualTo("new-review");
        assertThat(result.verifiedStay()).isTrue();
        assertThat(result.rating()).isEqualTo(5);
        assertThat(result.textStatus()).isEqualTo("HIDDEN");
        assertThat(result.comment()).isNotBlank().doesNotContain("Flagged comment");
        verify(moderation).record("ROOM_REVIEW_TEXT", "new-review", "viewer", 1, "Flagged comment", evaluation);
    }

    @Test
    void landlordReplyIsTrimmedModeratedAndReturnedForVisibleReview() {
        var review = replyTarget(false, "owner");
        var evaluation = new Evaluation("VISIBLE", null);
        when(moderation.evaluate("LANDLORD_REVIEW_REPLY", "Thank you")).thenReturn(evaluation);

        var result = reviewService().reply("owner", ReviewType.LANDLORD, "review",
                new ReviewReplyRequest("  Thank you  "));

        assertThat(review.getLandlordReply()).isEqualTo("Thank you");
        assertThat(result.landlordReply()).isEqualTo("Thank you");
        verify(moderation).record("LANDLORD_REVIEW_REPLY", "review", "owner", 1, "Thank you", evaluation);
        verify(landlords).flush();
    }

    @Test
    void hiddenReviewRejectsLandlordReply() {
        replyTarget(true, "owner");
        assertError(REVIEW_HIDDEN, () -> reviewService().reply("owner", ReviewType.LANDLORD,
                "review", new ReviewReplyRequest("Thank you")));
        verifyNoInteractions(moderation);
    }

    @Test
    void anotherLandlordCannotReplyToReview() {
        replyTarget(false, "other");
        assertError(UNAUTHORIZED, () -> reviewService().reply("owner", ReviewType.LANDLORD,
                "review", new ReviewReplyRequest("Thank you")));
        verifyNoInteractions(moderation);
    }

    @Test
    void listingReviewPageFillsMissingStarBucketsAndHandlesMissingAuthorName() {
        var source = mock(ReviewService.class);
        var review = new ReviewResponse("review", ReviewType.ROOM, 5, "Comment", null, null, null, null, null, true);
        when(source.listing("listing", "room", 1, 10)).thenReturn(PageResponse.<ReviewResponse>builder()
                .currentPage(1).pageSize(10).totalPages(2).totalElements(11L).data(List.of(review)).build());
        when(source.listingSummary("listing", "room")).thenReturn(new ReviewSummaryResponse(
                11, BigDecimal.valueOf(4.5), Map.of(5, 10L, 1, 1L), 0));

        var result = new ListingReviewServiceImpl(source, listings, CLOCK).get("listing", Target.ROOM, "room", 1, 10);

        assertThat(result.summary().averageRating()).isEqualTo(4.5);
        assertThat(result.summary().distribution()).containsExactly(new Distribution(5, 10),
                new Distribution(4, 0), new Distribution(3, 0), new Distribution(2, 0), new Distribution(1, 1));
        assertThat(result.reviews().getCurrentPage()).isEqualTo(1);
        assertThat(result.reviews().getData()).singleElement().satisfies(item -> {
            assertThat(item.authorName()).isNotBlank();
            assertThat(item.verifiedStay()).isTrue();
        });
    }

    @Test
    void landlordReviewPageResolvesOwnerFromPublicListing() {
        var source = mock(ReviewService.class);
        var listing = Listing.builder().property(Property.builder().landlord(User.builder().id("owner").build()).build())
                .build();
        when(listings.findPublicForReview("listing", LocalDateTime.now(CLOCK))).thenReturn(Optional.of(listing));
        when(source.landlord("owner", 0, 10)).thenReturn(PageResponse.<ReviewResponse>builder()
                .currentPage(0).pageSize(10).data(List.of()).build());
        when(source.landlordSummary("owner")).thenReturn(new ReviewSummaryResponse(0, null, Map.of(), null));
        var service = new ListingReviewServiceImpl(source, listings, CLOCK);

        assertThat(service.get("listing", Target.LANDLORD, null, 0, 10).summary().averageRating()).isNull();
        assertError(LISTING_NOT_FOUND, () -> service.get("missing", Target.LANDLORD, null, 0, 10));
    }

    @Test
    void creatingListingReportTracksOriginalListing() {
        var listing = reportableListing();
        when(reports.saveAndFlush(any(Report.class))).thenAnswer(call -> call.getArgument(0));

        reportService().create("viewer", new ReportCreateRequest(ReportTargetType.LISTING,
                "listing", ReportReason.INVALID_PRICE, "  Incorrect price  "));

        verify(reportMapper).toResponse(argThat((Report report) -> report.getListing() == listing
                && report.getOriginListing() == listing && "owner".equals(report.getLandlord().getId())
                && "Incorrect price".equals(report.getDescription())));
    }

    @Test
    void duplicateOpenReportDoesNotCreateSecondReport() {
        reportableListing();
        when(reports.existsByTenant_IdAndListing_IdAndStatusIn(eq("viewer"), eq("listing"), anyList()))
                .thenReturn(true);

        assertError(REPORT_ALREADY_OPEN, () -> reportService().create("viewer", new ReportCreateRequest(
                ReportTargetType.LISTING, "listing", ReportReason.SCAM, null)));
        verify(reports, never()).saveAndFlush(any());
    }

    @Test
    void landlordReportRequiresConfirmedRentalRelationship() {
        stubReporter();
        when(users.findById("owner")).thenReturn(Optional.of(User.builder().id("owner").build()));

        assertError(REPORT_CONTRACT_REQUIRED, () -> reportService().create("viewer", new ReportCreateRequest(
                ReportTargetType.LANDLORD, "owner", ReportReason.SCAM, "Description")));
        verify(reports, never()).saveAndFlush(any());
    }

    @Test
    void reportCreationRejectsWrongReasonForTargetAndBlankOtherDescription() {
        stubReporter();
        assertError(INVALID_REQUEST, () -> reportService().create("viewer", new ReportCreateRequest(
                ReportTargetType.LANDLORD, "owner", ReportReason.INVALID_PRICE, "Wrong price")));
        assertError(INVALID_REQUEST, () -> reportService().create("viewer", new ReportCreateRequest(
                ReportTargetType.LISTING, "listing", ReportReason.OTHER, "   ")));
        verifyNoInteractions(reports, listings, agreements);
    }

    private Listing reportableListing() {
        stubReporter();
        var owner = User.builder().id("owner").build();
        var listing = Listing.builder().id("listing").property(Property.builder().landlord(owner).build()).build();
        when(listings.findPublicForReview("listing", LocalDateTime.now(CLOCK))).thenReturn(Optional.of(listing));
        return listing;
    }

    private void stubReporter() {
        var tenant = tenantViewer();
        when(users.findByIdForUpdate("viewer")).thenReturn(Optional.of(tenant));
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenant));
    }

    private LandlordReview replyTarget(boolean hidden, String ownerId) {
        var actor = User.builder().id("owner").userRoles(Set.of(
                UserRole.builder().role(Role.builder().code(RoleCode.LANDLORD).build()).build())).build();
        var owner = User.builder().id(ownerId).build();
        var tenant = tenantViewer();
        var agreement = RentalAgreement.builder().id("agreement").landlord(owner).tenant(tenant)
                .status(RentalAgreementStatus.ACTIVE).build();
        var review = LandlordReview.builder().id("review").landlord(owner).tenant(tenant)
                .rentalAgreement(agreement).hidden(hidden).build();
        when(users.findByIdWithRolesAndPermissions("owner")).thenReturn(Optional.of(actor));
        when(landlords.lock("review")).thenReturn(Optional.of(review));
        return review;
    }

    private ReviewServiceImpl reviewService() {
        return new ReviewServiceImpl(rooms, landlords, tenants, agreements, listings, users,
                Mappers.getMapper(ReviewMapper.class), CLOCK, moderation, rentalRooms);
    }

    @ParameterizedTest
    @EnumSource(ReportTargetType.class)
    void reasonsAlwaysIncludeOtherAndOnlySupportRequestedTarget(ReportTargetType target) {
        assertThat(service.reasons(target)).contains(ReportReason.OTHER)
                .doesNotHaveDuplicates().allMatch(reason -> reason.supports(target));
    }

    @Test
    void unrelatedUserCannotReadReportDetail() {
        activeViewer();
        when(reports.findById("report")).thenReturn(Optional.of(Report.builder()
                .tenant(User.builder().id("reporter").build()).build()));

        assertError(UNAUTHORIZED, () -> service.detail("viewer", "report"));
    }

    @Test
    void userWithoutHandlePermissionCannotAssignReport() {
        activeViewer();

        assertError(UNAUTHORIZED, () -> service.assign("viewer", "report"));
        verifyNoInteractions(reports);
    }

    @Test
    void reportReadPermissionAllowsListingReportsAndPreservesPagination() {
        permittedHandler("REPORT_READ");
        var page = PageRequest.of(1, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(reports.findAll(org.mockito.ArgumentMatchers.<Specification<Report>>any(), eq(page)))
                .thenReturn(Page.empty(page));

        var result = reportService().admin("handler", ReportStatus.PROCESSING, ReportReason.SCAM, 1, 10);

        assertThat(result.getCurrentPage()).isEqualTo(1);
        assertThat(result.getPageSize()).isEqualTo(10);
        assertThat(result.getData()).isEmpty();
    }

    @Test
    void reportHandlePermissionAloneDoesNotGrantAccessToAdminList() {
        reportHandler();

        assertError(UNAUTHORIZED, () -> reportService().admin("handler", null, null, 0, 10));

        verifyNoInteractions(reports);
    }

    @Test
    void reportOwnerMayUploadBeforeReachingEvidenceLimit() {
        stubOwnedReport(ReportStatus.PENDING);
        when(evidences.countByReport_Id("report")).thenReturn(4L, 5L);

        service.checkUpload("viewer", "report");
        assertError(IMAGE_TOO_MANY, () -> service.checkUpload("viewer", "report"));
    }

    @Test
    void reportOwnerCannotUploadAfterReportEntersProcessing() {
        stubOwnedReport(ReportStatus.PROCESSING);

        assertError(REPORT_NOT_PENDING, () -> service.checkUpload("viewer", "report"));
        verifyNoInteractions(evidences);
    }

    @Test
    void handlerCanAssignPendingReportAndNotifyReporter() {
        var handler = reportHandler();
        var report = Report.builder().id("report").tenant(tenantViewer()).status(ReportStatus.PENDING).build();
        when(reports.lock("report")).thenReturn(Optional.of(report));

        reportService().assign("handler", "report");

        assertThat(report.getStatus()).isEqualTo(ReportStatus.PROCESSING);
        assertThat(report.getHandledBy()).isSameAs(handler);
        verify(notifications).enqueue(eq("viewer"), eq(NotificationType.REPORT), anyString(),
                anyString(), eq("REPORT"), eq("report"));
        verify(reports).flush();
        verify(reportMapper).toResponse(report);
    }

    @Test
    void closingReportAsRejectedDoesNotApplySanction() {
        var report = processingReport();

        reportService().close("handler", "report", ReportStatus.REJECTED,
                new ReportResolutionRequest("  Insufficient evidence  "));

        assertThat(report.getStatus()).isEqualTo(ReportStatus.REJECTED);
        assertThat(report.getResolutionNote()).isEqualTo("Insufficient evidence");
        assertThat(report.getResolvedAt()).isEqualTo(LocalDateTime.now(CLOCK));
        verifyNoInteractions(jdbc);
    }

    @Test
    void confirmingFirstViolationRecordsWarningAndClosesReport() {
        var report = processingReport();
        when(jdbc.queryForObject("SELECT confirmed_report_count FROM users WHERE id=?", Integer.class, "owner"))
                .thenReturn(0);

        reportService().close("handler", "report", ReportStatus.RESOLVED,
                new ReportResolutionRequest("Evidence confirmed"));

        assertThat(report.getStatus()).isEqualTo(ReportStatus.RESOLVED);
        assertThat(report.getWarningLevel()).isEqualTo(1);
        assertThat(report.getSanctionAction()).isEqualTo("WARNING");
        verify(jdbc).update("UPDATE users SET confirmed_report_count=confirmed_report_count+1,updated_at=? WHERE id=?",
                LocalDateTime.now(CLOCK), "owner");
    }

    @Test
    void secondViolationRequiresRelatedListingBeforeClosingReport() {
        var report = processingReport();
        when(jdbc.queryForObject("SELECT confirmed_report_count FROM users WHERE id=?", Integer.class, "owner"))
                .thenReturn(1);

        assertError(REPORT_RELATED_LISTING_REQUIRED, () -> reportService().close("handler", "report",
                ReportStatus.RESOLVED, new ReportResolutionRequest("Evidence confirmed")));

        assertThat(report.getStatus()).isEqualTo(ReportStatus.PROCESSING);
        verifyNoInteractions(notifications);
    }

    @Test
    void secondViolationHidesRelatedListingAndSuppressesOwnerPriority() {
        var report = processingReport();
        when(jdbc.queryForObject("SELECT confirmed_report_count FROM users WHERE id=?", Integer.class, "owner"))
                .thenReturn(1);
        when(jdbc.update(contains("SET l.status='HIDDEN'"), eq(LocalDateTime.now(CLOCK)),
                eq("listing"), eq("owner"))).thenReturn(1);

        reportService().close("handler", "report", ReportStatus.RESOLVED,
                new ReportResolutionRequest("Evidence confirmed", "listing"));

        assertThat(report.getStatus()).isEqualTo(ReportStatus.RESOLVED);
        assertThat(report.getWarningLevel()).isEqualTo(2);
        assertThat(report.getSanctionedListingId()).isEqualTo("listing");
        assertThat(report.getSanctionAction()).isEqualTo("HIDE_LISTING_AND_SUPPRESS_PRIORITY");
        verify(jdbc).update(contains("l.priority_suppressed=1"), eq(LocalDateTime.now(CLOCK)), eq("owner"));
        verify(jdbc).update(contains("UPDATE boost_allocations"), eq("owner"));
    }

    @Test
    void thirdViolationBlocksAccountAndInvalidatesAuthenticationVersion() {
        var report = processingReport();
        when(jdbc.queryForObject("SELECT confirmed_report_count FROM users WHERE id=?", Integer.class, "owner"))
                .thenReturn(2);

        reportService().close("handler", "report", ReportStatus.RESOLVED,
                new ReportResolutionRequest("Evidence confirmed"));

        assertThat(report.getStatus()).isEqualTo(ReportStatus.RESOLVED);
        assertThat(report.getWarningLevel()).isEqualTo(3);
        assertThat(report.getSanctionAction()).isEqualTo("BLOCK_ACCOUNT");
        verify(jdbc).update("UPDATE users SET status='BLOCKED',auth_version=auth_version+1 WHERE id=?", "owner");
    }

    @Test
    void moderatorCanHideReviewAndRestoreItWithAuditFieldsCleared() {
        permittedHandler("REVIEW_MODERATE");
        var tenant = tenantViewer();
        var owner = User.builder().id("owner").fullName("Owner").build();
        var agreement = RentalAgreement.builder().id("agreement").tenant(tenant).landlord(owner)
                .status(RentalAgreementStatus.ACTIVE).build();
        var review = LandlordReview.builder().id("review").tenant(tenant).landlord(owner)
                .rentalAgreement(agreement).build();
        when(landlords.lock("review")).thenReturn(Optional.of(review));
        when(reviewMapper.toResponse(review)).thenReturn(mock(ReviewResponse.class));
        var service = new ReviewServiceImpl(rooms, landlords, tenants, agreements, null, users, reviewMapper,
                CLOCK, null, rentalRooms);

        var hidden = service.visibility("handler", ReviewType.LANDLORD, "review",
                new ReviewVisibilityRequest(true, "  Personal information  "));
        var visible = service.visibility("handler", ReviewType.LANDLORD, "review",
                new ReviewVisibilityRequest(false, null));

        assertThat(hidden.hidden()).isTrue();
        assertThat(hidden.hiddenBy()).isEqualTo("handler");
        assertThat(hidden.hiddenAt()).isEqualTo(LocalDateTime.now(CLOCK));
        assertThat(hidden.hiddenReason()).isEqualTo("Personal information");
        assertThat(visible.hidden()).isFalse();
        assertThat(visible.hiddenBy()).isNull();
        assertThat(visible.hiddenAt()).isNull();
        assertThat(visible.hiddenReason()).isNull();
        verify(landlords, times(2)).flush();
    }

    private Report processingReport() {
        var handler = reportHandler();
        var owner = User.builder().id("owner").build();
        var report = Report.builder().id("report").tenant(tenantViewer()).landlord(owner)
                .handledBy(handler).status(ReportStatus.PROCESSING).build();
        when(reports.landlordId("report")).thenReturn(Optional.of("owner"));
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(owner));
        when(reports.lock("report")).thenReturn(Optional.of(report));
        return report;
    }

    private User reportHandler() {
        return permittedHandler("REPORT_HANDLE");
    }

    private User permittedHandler(String code) {
        return permittedHandler(Set.of(code));
    }

    private User permittedHandler(Set<String> codes) {
        var permissions = codes.stream().map(code -> RolePermission.builder()
                .permission(Permission.builder().code(code).build()).build())
                .collect(java.util.stream.Collectors.toSet());
        var role = Role.builder().code(RoleCode.ADMIN).rolePermissions(permissions).build();
        var handler = User.builder().id("handler").userRoles(Set.of(UserRole.builder().role(role).build())).build();
        when(users.findByIdWithRolesAndPermissions("handler")).thenReturn(Optional.of(handler));
        return handler;
    }

    @Test
    void listingSummaryWeightsRatingsAndCountsRepliesAcrossBuckets() {
        var listing = Listing.builder().property(Property.builder().id("property").build()).build();
        when(listings.findPublicForReview("listing", LocalDateTime.now(CLOCK))).thenReturn(Optional.of(listing));
        when(rentalRooms.existsByIdAndProperty_Id("room", "property")).thenReturn(true);
        var fiveStars = mock(RatingCount.class);
        when(fiveStars.getRating()).thenReturn(5);
        when(fiveStars.getTotal()).thenReturn(3L);
        when(fiveStars.getReplied()).thenReturn(2L);
        var twoStars = mock(RatingCount.class);
        when(twoStars.getRating()).thenReturn(2);
        when(twoStars.getTotal()).thenReturn(1L);
        when(rooms.ratings("room", "property")).thenReturn(List.of(fiveStars, twoStars));

        var result = reviewService().listingSummary("listing", "room");

        assertThat(result.totalReviews()).isEqualTo(4);
        assertThat(result.averageRating()).isEqualByComparingTo("4.3");
        assertThat(result.distribution()).containsExactlyEntriesOf(
                new java.util.TreeMap<>(Map.of(1, 0L, 2, 1L, 3, 0L, 4, 0L, 5, 3L)));
        assertThat(result.replyRate()).isEqualTo(50);
    }

    @Test
    void listingSummaryRejectsRoomFromAnotherProperty() {
        var listing = Listing.builder().property(Property.builder().id("property").build()).build();
        when(listings.findPublicForReview("listing", LocalDateTime.now(CLOCK))).thenReturn(Optional.of(listing));

        assertError(ROOM_NOT_FOUND, () -> reviewService().listingSummary("listing", "other-room"));
        verifyNoInteractions(rooms);
    }

    @Test
    void reportSummaryIncludesStatesWithZeroReports() {
        permittedHandler("REPORT_READ");
        var count = mock(ReportRepository.StatusCount.class);
        when(count.getStatus()).thenReturn(ReportStatus.PROCESSING);
        when(count.getTotal()).thenReturn(4L);
        when(reports.counts()).thenReturn(List.of(count));

        var summary = reportService().summary("handler");

        assertThat(summary.keySet()).containsExactlyInAnyOrder(ReportStatus.values());
        assertThat(summary.get(ReportStatus.PROCESSING)).isEqualTo(4);
        assertThat(summary.get(ReportStatus.PENDING)).isZero();
    }

    @Test
    void sanctionOptionsAreScopedToAssignedHandlerAndReportedOwnerListings() {
        var handler = permittedHandler(Set.of("REPORT_READ", "REPORT_HANDLE"));
        var owner = User.builder().id("owner").confirmedReportCount(3).build();
        var report = Report.builder().handledBy(handler).landlord(owner).status(ReportStatus.PROCESSING).build();
        var listing = Listing.builder().id("listing").title("Room").status(ListingStatus.PUBLISHED).build();
        when(reports.findById("report")).thenReturn(Optional.of(report));
        when(listings.findAllByProperty_Landlord_IdOrderByCreatedAtDesc("owner")).thenReturn(List.of(listing));

        var options = reportService().sanctionOptions("handler", "report");

        assertThat(options.nextWarningLevel()).isEqualTo(3);
        assertThat(options.listings()).singleElement().satisfies(option -> {
            assertThat(option.id()).isEqualTo("listing");
            assertThat(option.status()).isEqualTo("PUBLISHED");
        });
        report.setHandledBy(null);
        assertError(REPORT_NOT_ASSIGNED_TO_YOU, () -> reportService().sanctionOptions("handler", "report"));
        verify(listings).findAllByProperty_Landlord_IdOrderByCreatedAtDesc("owner");
    }

    private ReportServiceImpl reportService() {
        return new ReportServiceImpl(reports, evidences, users, listings, agreements, notifications, reportMapper, CLOCK, jdbc);
    }

    @Test
    void tenantCanReadOwnReviewsButCannotReadAnotherTenantsReviews() {
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenantViewer()));
        when(users.existsById("viewer")).thenReturn(true);
        var page = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(tenants.findAll(org.mockito.ArgumentMatchers.<Specification<TenantReview>>any(), eq(page)))
                .thenReturn(Page.empty(page));

        assertThat(reviewService().tenant("viewer", "viewer", 0, 10).getData()).isEmpty();
        assertThat(reviewService().tenantSummary("viewer", "viewer").totalReviews()).isZero();
        assertError(UNAUTHORIZED, () -> reviewService().tenant("viewer", "other", 0, 10));
        verify(users, never()).existsById("other");
    }

    @ParameterizedTest
    @EnumSource(ReviewType.class)
    void mineAndAdminReviewPagesRouteToRepositoryForRequestedType(ReviewType type) {
        permittedHandler("REVIEW_READ");
        var page = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        switch (type) {
            case ROOM -> when(rooms.findAll(org.mockito.ArgumentMatchers.<Specification<RoomReview>>any(), eq(page)))
                    .thenReturn(Page.empty(page));
            case LANDLORD -> when(landlords.findAll(org.mockito.ArgumentMatchers.<Specification<LandlordReview>>any(), eq(page)))
                    .thenReturn(Page.empty(page));
            case TENANT -> when(tenants.findAll(org.mockito.ArgumentMatchers.<Specification<TenantReview>>any(), eq(page)))
                    .thenReturn(Page.empty(page));
        }

        assertThat(reviewService().mine("handler", type, 0, 10).getPageSize()).isEqualTo(10);
        assertThat(reviewService().admin("handler", type, true, "target", 0, 10).getData()).isEmpty();
        assertError(INVALID_REQUEST, () -> reviewService().admin("handler", type, true, "target", -1, 10));
    }

    @Test
    void publicRoomReviewListSupportsWholePropertyAndSingleRoom() {
        var listing = Listing.builder().property(Property.builder().id("property").build()).build();
        when(listings.findPublicForReview("listing", LocalDateTime.now(CLOCK))).thenReturn(Optional.of(listing));
        when(rentalRooms.existsByIdAndProperty_Id("room", "property")).thenReturn(true);
        var page = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(rooms.findAll(org.mockito.ArgumentMatchers.<Specification<RoomReview>>any(), eq(page)))
                .thenReturn(Page.empty(page));

        assertThat(reviewService().listing("listing", null, 0, 10).getData()).isEmpty();
        assertThat(reviewService().listing("listing", "room", 0, 10).getData()).isEmpty();
        verify(rooms, times(2)).findAll(org.mockito.ArgumentMatchers.<Specification<RoomReview>>any(), eq(page));
    }

    @Test
    void publicLandlordReviewsRequirePublicListingAndReturnEmptySummaryWhenUnrated() {
        when(listings.hasPublicListing("owner", LocalDateTime.now(CLOCK))).thenReturn(true);
        var page = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(landlords.findAll(org.mockito.ArgumentMatchers.<Specification<LandlordReview>>any(), eq(page)))
                .thenReturn(Page.empty(page));

        assertThat(reviewService().landlord("owner", 0, 10).getData()).isEmpty();
        var summary = reviewService().landlordSummary("owner");
        assertThat(summary.averageRating()).isNull();
        assertThat(summary.replyRate()).isNull();
        assertError(USER_NOT_FOUND, () -> reviewService().landlordSummary("no-public-listings"));
    }

    @Test
    void reportOwnerCanReadDetailAndEvidenceButNeedsPermissionForListingDetail() {
        stubOwnedReport(ReportStatus.PENDING);
        var detail = reportService().detail("viewer", "report");
        assertThat(detail.evidences()).isEmpty();
        verify(evidences).findByReport_IdOrderByCreatedAtAscIdAsc("report");
        assertError(UNAUTHORIZED, () -> reportService().listingDetail("viewer", "report", "listing"));
        verifyNoInteractions(listings);
    }

    @Test
    void reportListingDetailRejectsUnrelatedLandlordListing() {
        permittedHandler("REPORT_READ");
        var owner = User.builder().id("owner").build();
        when(reports.findById("report")).thenReturn(Optional.of(Report.builder().landlord(owner).build()));
        var unrelated = Listing.builder().id("unrelated")
                .property(Property.builder().landlord(User.builder().id("other").build()).build()).build();
        when(listings.findById("unrelated")).thenReturn(Optional.of(unrelated));

        assertError(LISTING_NOT_FOUND, () -> reportService().listingDetail("handler", "report", "unrelated"));
    }

    @Test
    void tenantReportListRequiresValidPageAndSize() {
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenantViewer()));
        var page = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(reports.findAll(org.mockito.ArgumentMatchers.<Specification<Report>>any(), eq(page)))
                .thenReturn(Page.empty(page));

        assertThat(reportService().mine("viewer", ReportStatus.PENDING, 0, 10).getData()).isEmpty();
        assertError(INVALID_REQUEST, () -> reportService().mine("viewer", null, 0, 51));
    }

    @Test
    void landlordReceivedRoomReviewIncludesRentalContextAndReplyEligibility() {
        var owner = User.builder().id("owner").userRoles(Set.of(
                UserRole.builder().role(Role.builder().code(RoleCode.LANDLORD).build()).build())).build();
        var tenant = tenantViewer();
        var property = Property.builder().id("property").name("Building").build();
        var room = Room.builder().id("room").roomNumber("101").property(property).build();
        var agreement = RentalAgreement.builder().id("agreement").room(room).landlord(owner).tenant(tenant)
                .status(RentalAgreementStatus.ACTIVE).build();
        var review = RoomReview.builder().id("review").rentalAgreement(agreement).room(room).tenant(tenant)
                .rating(4).hidden(false).build();
        when(users.findByIdWithRolesAndPermissions("owner")).thenReturn(Optional.of(owner));
        var page = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(rooms.findAll(org.mockito.ArgumentMatchers.<Specification<RoomReview>>any(), eq(page)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(review), page, 1));

        var result = reviewService().received("owner", ReviewType.ROOM, 0, 10).getData().getFirst();

        assertThat(result.rentalAgreementId()).isEqualTo("agreement");
        assertThat(result.propertyId()).isEqualTo("property");
        assertThat(result.roomNumber()).isEqualTo("101");
        assertThat(result.targetName()).isEqualTo("Building - 101");
        assertThat(result.canReply()).isTrue();
        assertError(INVALID_REQUEST, () -> reviewService().received("owner", ReviewType.TENANT, 0, 10));
    }

    @Test
    void landlordReportLinksOriginalListingOnlyWithinConfirmedAgreementProperty() {
        var reporter = tenantViewer();
        var owner = User.builder().id("owner").build();
        var property = Property.builder().id("property").landlord(owner).build();
        var room = Room.builder().property(property).build();
        var date = LocalDateTime.now(CLOCK);
        var agreement = RentalAgreement.builder().tenant(reporter).landlord(owner)
                .status(RentalAgreementStatus.ACTIVE).tenantConfirmedAt(date).landlordConfirmedAt(date)
                .room(room).build();
        var listing = Listing.builder().id("listing").property(property).build();
        stubReporter();
        when(users.findById("owner")).thenReturn(Optional.of(owner));
        when(agreements.hasConfirmedRelationship(eq("viewer"), eq("owner"), anyList())).thenReturn(true);
        when(agreements.findById("agreement")).thenReturn(Optional.of(agreement));
        when(listings.findById("listing")).thenReturn(Optional.of(listing));
        when(reports.saveAndFlush(any(Report.class))).thenAnswer(call -> call.getArgument(0));
        var body = new ReportCreateRequest(ReportTargetType.LANDLORD, "owner", ReportReason.SCAM,
                "Description", "listing", "agreement");

        reportService().create("viewer", body);

        verify(reports).saveAndFlush(argThat(report -> report.getOriginListing() == listing
                && report.getListing() == null && report.getLandlord() == owner));
        listing.setProperty(Property.builder().id("different-property").landlord(owner).build());
        assertError(INVALID_REQUEST, () -> reportService().create("viewer", body));
        verify(reports, times(1)).saveAndFlush(any(Report.class));
    }

    private void stubOwnedReport(ReportStatus status) {
        var tenant = tenantViewer();
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(tenant));
        when(reports.findById("report")).thenReturn(Optional.of(
                Report.builder().tenant(tenant).status(status).build()));
    }

    private User tenantViewer() {
        return User.builder().id("viewer").status(UserStatus.ACTIVE).userRoles(Set.of(
                UserRole.builder().role(Role.builder().code(RoleCode.TENANT).build()).build())).build();
    }

    private void activeViewer() {
        when(users.findByIdWithRolesAndPermissions("viewer")).thenReturn(Optional.of(
                User.builder().id("viewer").status(UserStatus.ACTIVE).build()));
    }
}
