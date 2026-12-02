package com.tamdaptit.rentalmanagement.identity.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record UserOverviewResponse(
    List<AgreementSummary> agreements,
    List<ListingSummary> listings,
    ReviewOverview reviews,
    List<ReportSummary> reports
) {
    public record AgreementSummary(
        String id,
        String agreementCode,
        String roomNumber,
        String propertyName,
        String roleInAgreement,
        String counterpartyId,
        String counterpartyName,
        BigDecimal price,
        LocalDate startDate,
        LocalDate endDate,
        String status
    ) {}

    public record ListingSummary(
        String id,
        String title,
        String propertyName,
        String status,
        LocalDateTime createdAt
    ) {}

    public record ReviewOverview(
        double avgRating,
        int totalCount,
        List<ReviewItem> items
    ) {}

    public record ReviewItem(
        String id,
        String targetType,
        String reviewerId,
        String reviewerName,
        int rating,
        String comment,
        boolean hidden,
        LocalDateTime createdAt
    ) {}

    public record ReportSummary(
        String id,
        String roleInReport,
        String reasonCode,
        String status,
        int warningLevel,
        LocalDateTime createdAt
    ) {}
}
