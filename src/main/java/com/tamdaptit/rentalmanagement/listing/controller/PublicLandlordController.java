package com.tamdaptit.rentalmanagement.listing.controller;

import java.security.Principal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

import com.tamdaptit.rentalmanagement.common.dto.ApiResponse;
import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.common.exception.AppException;
import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.listing.dto.response.LandlordContactRevealResponse;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingResponse;
import com.tamdaptit.rentalmanagement.listing.dto.response.PublicLandlordProfileResponse;
import com.tamdaptit.rentalmanagement.listing.repository.ListingRepository;
import com.tamdaptit.rentalmanagement.listing.service.ListingService;
import com.tamdaptit.rentalmanagement.review.service.ReviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/landlords")
@RequiredArgsConstructor
public class PublicLandlordController {
    private final UserRepository users;
    private final ListingRepository listings;
    private final ListingService listingService;
    private final ReviewService reviewService;
    private final Clock subscriptionClock;
    private final JdbcTemplate jdbc;

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public ApiResponse<PublicLandlordProfileResponse> profile(@PathVariable String id) {
        User landlord = findActiveLandlord(id);
        LocalDateTime now = LocalDateTime.now(subscriptionClock);
        Object[] row = listings.summarizePublicByLandlord(id, now).stream().findFirst().orElse(null);
        long totalProperties = row != null ? ((Number) row[0]).longValue() : 0L;
        long totalListings = row != null ? ((Number) row[1]).longValue() : 0L;
        long totalViews = row != null ? ((Number) row[2]).longValue() : 0L;
        long listingContacts = row != null ? ((Number) row[3]).longValue() : 0L;
        long availableRooms = listings.countAvailableRoomsByLandlord(id, now);
        var reviewSummary = reviewService.landlordSummary(id);

        return ApiResponse.success(new PublicLandlordProfileResponse(
            landlord.getId(),
            landlord.getFullName(),
            landlord.getAvatarUrl(),
            landlord.getCreatedAt(),
            landlord.getPhoneVerifiedAt() != null,
            landlord.getEmailVerifiedAt() != null,
            landlord.getPhone() != null && !landlord.getPhone().isBlank(),
            landlord.getEmail() != null && !landlord.getEmail().isBlank(),
            new PublicLandlordProfileResponse.Stats(
                totalProperties,
                totalListings,
                availableRooms,
                totalViews,
                listingContacts,
                reviewSummary.averageRating(),
                reviewSummary.totalReviews(),
                reviewSummary.replyRate(),
                reviewSummary.distribution()
            )
        ));
    }

    @GetMapping("/{id}/listings")
    public ApiResponse<PageResponse<ListingResponse>> publishedListings(
        @PathVariable String id,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "12") int size
    ) {
        findActiveLandlord(id);
        return ApiResponse.success(listingService.getPublishedByLandlord(id, page, size));
    }

    @PostMapping("/{id}/reveal-contact")
    @Transactional
    public ApiResponse<LandlordContactRevealResponse> revealContact(
        @PathVariable String id,
        @RequestParam(defaultValue = "ALL") String type,
        Principal principal
    ) {
        User landlord = findActiveLandlord(id);
        String normalized = type == null ? "ALL" : type.trim().toUpperCase();
        boolean includePhone = "ALL".equals(normalized) || "PHONE".equals(normalized);
        boolean includeEmail = "ALL".equals(normalized) || "EMAIL".equals(normalized);
        String phone = includePhone && landlord.getPhone() != null && !landlord.getPhone().isBlank()
            ? landlord.getPhone().trim()
            : null;
        String email = includeEmail && landlord.getEmail() != null && !landlord.getEmail().isBlank()
            ? landlord.getEmail().trim()
            : null;

        LocalDateTime now = LocalDateTime.now(subscriptionClock);
        String viewerId = principal == null ? null : principal.getName();
        if ((phone != null || email != null) && !landlord.getId().equals(viewerId)) {
            listings.findPublishedByLandlord(id, now, PageRequest.of(0, 1))
                .getContent()
                .stream()
                .findFirst()
                .ifPresent((listing) -> {
                    listings.incrementContactCount(listing.getId());
                    jdbc.update("""
                        INSERT INTO listing_daily_stats(id,listing_id,stat_date,view_count,contact_count) VALUES(UUID(),?,?,0,1)
                        ON DUPLICATE KEY UPDATE contact_count=COALESCE(contact_count,0)+1
                        """, listing.getId(), LocalDate.now(subscriptionClock));
                });
        }

        Object[] row = listings.summarizePublicByLandlord(id, now).stream().findFirst().orElse(null);
        long listingContacts = row != null ? ((Number) row[3]).longValue() : 0L;

        return ApiResponse.success(new LandlordContactRevealResponse(phone, email, listingContacts));
    }

    private User findActiveLandlord(String id) {
        User user = users.findById(id)
            .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AppException(ErrorCode.USER_NOT_FOUND);
        }
        return user;
    }
}
