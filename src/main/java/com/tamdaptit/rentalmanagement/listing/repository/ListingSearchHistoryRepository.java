package com.tamdaptit.rentalmanagement.listing.repository;

import com.tamdaptit.rentalmanagement.listing.entity.ListingSearchHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ListingSearchHistoryRepository extends JpaRepository<ListingSearchHistory, String> {
}
