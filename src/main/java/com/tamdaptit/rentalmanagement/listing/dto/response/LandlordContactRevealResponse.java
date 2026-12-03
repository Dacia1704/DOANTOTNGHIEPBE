package com.tamdaptit.rentalmanagement.listing.dto.response;

public record LandlordContactRevealResponse(
    String phone,
    String email,
    long contactReveals
) {}
