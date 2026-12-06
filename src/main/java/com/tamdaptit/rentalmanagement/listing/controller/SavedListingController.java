package com.tamdaptit.rentalmanagement.listing.controller;

import java.security.Principal;
import java.util.List;

import com.tamdaptit.rentalmanagement.common.dto.ApiResponse;
import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingResponse;
import com.tamdaptit.rentalmanagement.listing.service.SavedListingService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/listings")
@RequiredArgsConstructor
public class SavedListingController {
    private final SavedListingService service;

    @GetMapping("/saved")
    public ApiResponse<PageResponse<ListingResponse>> saved(
        Principal principal,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "12") int size
    ) {
        return ApiResponse.success(service.getSavedListings(principal.getName(), page, size));
    }

    @GetMapping("/saved/ids")
    public ApiResponse<List<String>> savedIds(Principal principal) {
        return ApiResponse.success(service.getSavedIds(principal.getName()));
    }

    @PostMapping("/{id}/save")
    public ApiResponse<Void> save(Principal principal, @PathVariable String id) {
        service.save(principal.getName(), id);
        return ApiResponse.success(null);
    }

    @DeleteMapping("/{id}/save")
    public ApiResponse<Void> unsave(Principal principal, @PathVariable String id) {
        service.unsave(principal.getName(), id);
        return ApiResponse.success(null);
    }
}
