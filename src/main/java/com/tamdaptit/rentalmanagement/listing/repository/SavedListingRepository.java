package com.tamdaptit.rentalmanagement.listing.repository;

import java.time.LocalDateTime;
import java.util.List;

import com.tamdaptit.rentalmanagement.listing.entity.Listing;
import com.tamdaptit.rentalmanagement.listing.entity.SavedListing;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SavedListingRepository extends JpaRepository<SavedListing, String> {
    boolean existsByTenant_IdAndListing_Id(String tenantId, String listingId);

    void deleteByTenant_IdAndListing_Id(String tenantId, String listingId);

    @Query("""
        select s.listing.id from SavedListing s
        where s.tenant.id = :tenantId
        order by s.createdAt desc, s.id desc
        """)
    List<String> findSavedListingIds(@Param("tenantId") String tenantId);

    @Query(
        value = """
            select s.listing from SavedListing s
            where s.tenant.id = :tenantId
              and s.listing.status = com.tamdaptit.rentalmanagement.listing.entity.enums.ListingStatus.PUBLISHED
              and (s.listing.expiresAt is null or s.listing.expiresAt > :now)
              and s.listing.property.landlord.status = com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus.ACTIVE
            order by s.createdAt desc, s.id desc
            """,
        countQuery = """
            select count(s) from SavedListing s
            where s.tenant.id = :tenantId
              and s.listing.status = com.tamdaptit.rentalmanagement.listing.entity.enums.ListingStatus.PUBLISHED
              and (s.listing.expiresAt is null or s.listing.expiresAt > :now)
              and s.listing.property.landlord.status = com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus.ACTIVE
            """
    )
    Page<Listing> findSavedPublishedListings(
        @Param("tenantId") String tenantId,
        @Param("now") LocalDateTime now,
        Pageable pageable
    );
}
