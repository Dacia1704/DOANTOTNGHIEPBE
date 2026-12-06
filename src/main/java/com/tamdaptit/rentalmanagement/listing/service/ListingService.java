package com.tamdaptit.rentalmanagement.listing.service;

import java.util.List;

import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.listing.dto.request.ListingContentRequest;
import com.tamdaptit.rentalmanagement.listing.dto.request.ListingRequest;
import com.tamdaptit.rentalmanagement.listing.dto.request.ListingSearchRequest;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingPriceStatisticsResponse;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingResponse;
import com.tamdaptit.rentalmanagement.listing.entity.Listing;
import com.tamdaptit.rentalmanagement.listing.entity.enums.ListingStatus;
import org.springframework.data.domain.Page;

public interface ListingService {
    List<ListingResponse> searchCandidates(ListingSearchRequest request);

    List<ListingResponse> searchPublishedMap(ListingSearchRequest request);

    List<ListingPriceStatisticsResponse> priceStatistics(
        String provinceId,
        String wardId
    );

    ListingResponse create(String landlordId, ListingRequest request);

    ListingResponse updateContent(
        String landlordId,
        String id,
        ListingContentRequest request
    );

    ListingResponse submit(String landlordId, String id);

    ListingResponse approve(String adminId, String id);

    ListingResponse reject(
        String adminId,
        String id,
        String reason
    );

    ListingResponse hide(String landlordId, String id);

    ListingResponse setPriority(
        String landlordId,
        String id,
        int level
    );

    PageResponse<ListingResponse> getPublished(int page, int size);

    PageResponse<ListingResponse> getPublishedByLandlord(String landlordId, int page, int size);

    PageResponse<ListingResponse> searchPublished(
        int page,
        int size,
        ListingSearchRequest request
    );

    PageResponse<ListingResponse> getAllForAdmin(
        int page,
        int size,
        ListingStatus status
    );

    ListingResponse getPublishedById(String id);

    ListingResponse getByIdForAdmin(String id);

    PageResponse<ListingResponse> getMine(
        String landlordId,
        int page,
        int size
    );

    PageResponse<ListingResponse> getPending(int page, int size);

    PageResponse<ListingResponse> toPublishedPage(Page<Listing> listings);

    void refreshOwner(String landlordId);
}
