package com.tamdaptit.rentalmanagement.listing.service;

import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.listing.dto.request.ListingSearchRequest;
import com.tamdaptit.rentalmanagement.listing.entity.ListingSearchHistory;
import com.tamdaptit.rentalmanagement.listing.repository.ListingSearchHistoryRepository;
import com.tamdaptit.rentalmanagement.room.entity.RoomType;
import com.tamdaptit.rentalmanagement.room.repository.RoomTypeRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ghi lại lịch sử tìm kiếm của người dùng đã đăng nhập để AI Service và hệ thống gợi ý tham khảo.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ListingSearchHistoryService {
    private final ListingSearchHistoryRepository historyRepository;
    private final RoomTypeRepository roomTypeRepository;
    private final EntityManager entityManager;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSearch(
        String userId,
        ListingSearchHistory.Source source,
        ListingSearchRequest query,
        int resultCount
    ) {
        if (userId == null || userId.isBlank() || query == null || !hasSearchCriteria(query)) {
            return;
        }
        try {
            String roomTypeId = null;
            if (query.roomTypeName() != null && !query.roomTypeName().isBlank()) {
                roomTypeId = roomTypeRepository
                    .findByNameIgnoreCase(query.roomTypeName().trim())
                    .map(RoomType::getId)
                    .orElse(null);
            }
            String keyword = query.keyword() != null && !query.keyword().isBlank()
                ? query.keyword().trim()
                : null;
            ListingSearchHistory entry = ListingSearchHistory.builder()
                .user(entityManager.getReference(User.class, userId))
                .source(source)
                .keyword(keyword)
                .provinceId(blankToNull(query.provinceId()))
                .wardId(blankToNull(query.wardId()))
                .priceMin(query.minPrice())
                .priceMax(query.maxPrice())
                .areaMin(query.minArea())
                .areaMax(query.maxArea())
                .roomTypeId(roomTypeId)
                .resultCount(resultCount)
                .build();
            historyRepository.save(entry);
        } catch (Exception ex) {
            log.warn("Could not persist listing search history userId={}: {}", userId, ex.getMessage());
        }
    }

    private static boolean hasSearchCriteria(ListingSearchRequest q) {
        return hasText(q.keyword())
            || hasText(q.provinceId())
            || hasText(q.wardId())
            || hasText(q.roomTypeName())
            || q.minPrice() != null
            || q.maxPrice() != null
            || q.minArea() != null
            || q.maxArea() != null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String blankToNull(String value) {
        return hasText(value) ? value.trim() : null;
    }
}
