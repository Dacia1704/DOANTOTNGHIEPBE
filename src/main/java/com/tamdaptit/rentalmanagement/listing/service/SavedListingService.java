package com.tamdaptit.rentalmanagement.listing.service;

import java.util.List;

import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingResponse;

public interface SavedListingService {
    void save(String userId, String listingId);

    void unsave(String userId, String listingId);

    List<String> getSavedIds(String userId);

    PageResponse<ListingResponse> getSavedListings(String userId, int page, int size);
}
