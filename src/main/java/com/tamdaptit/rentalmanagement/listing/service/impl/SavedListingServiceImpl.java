package com.tamdaptit.rentalmanagement.listing.service.impl;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.common.exception.AppException;
import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingResponse;
import com.tamdaptit.rentalmanagement.listing.entity.SavedListing;
import com.tamdaptit.rentalmanagement.listing.repository.ListingRepository;
import com.tamdaptit.rentalmanagement.listing.repository.SavedListingRepository;
import com.tamdaptit.rentalmanagement.listing.service.ListingService;
import com.tamdaptit.rentalmanagement.listing.service.SavedListingService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SavedListingServiceImpl implements SavedListingService {
    private final SavedListingRepository savedListings;
    private final ListingRepository listings;
    private final UserRepository users;
    private final ListingService listingService;
    private final Clock clock;

    @Transactional
    @Override
    public void save(String userId, String listingId) {
        var now = LocalDateTime.now(clock);
        var listing = listings.findPublishedContact(listingId, now)
            .orElseThrow(() -> new AppException(ErrorCode.LISTING_NOT_FOUND));
        if (savedListings.existsByTenant_IdAndListing_Id(userId, listingId)) {
            return;
        }
        var user = users.findById(userId)
            .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        try {
            savedListings.saveAndFlush(
                SavedListing.builder()
                    .tenant(user)
                    .listing(listing)
                    .build()
            );
        } catch (DataIntegrityViolationException ignored) {
            // Concurrent save for the same (tenant_id, listing_id) is idempotent.
        }
    }

    @Transactional
    @Override
    public void unsave(String userId, String listingId) {
        savedListings.deleteByTenant_IdAndListing_Id(userId, listingId);
    }

    @Transactional(readOnly = true)
    @Override
    public List<String> getSavedIds(String userId) {
        return savedListings.findSavedListingIds(userId);
    }

    @Transactional(readOnly = true)
    @Override
    public PageResponse<ListingResponse> getSavedListings(String userId, int page, int size) {
        var now = LocalDateTime.now(clock);
        var pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100));
        return listingService.toPublishedPage(savedListings.findSavedPublishedListings(userId, now, pageable));
    }
}
