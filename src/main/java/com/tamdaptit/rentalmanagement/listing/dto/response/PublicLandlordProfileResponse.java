package com.tamdaptit.rentalmanagement.listing.dto.response;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

public record PublicLandlordProfileResponse(
    String id,
    String fullName,
    String avatarUrl,
    LocalDateTime joinedAt,
    boolean phoneVerified,
    boolean emailVerified,
    boolean hasPhone,
    boolean hasEmail,
    Stats stats
) {
    public record Stats(
        long totalProperties,
        long totalListings,
        long totalAvailableRooms,
        long totalViews,
        long contactReveals,
        BigDecimal averageRating,
        long totalReviews,
        Integer replyRate,
        Map<Integer, Long> ratingDistribution
    ) {}
}
