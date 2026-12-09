package com.tamdaptit.rentalmanagement.property.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.tamdaptit.rentalmanagement.property.entity.PropertyImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PropertyImageRepository extends JpaRepository<PropertyImage, String> {
    List<PropertyImage> findAllByProperty_IdOrderBySortOrderAsc(String propertyId);

    List<PropertyImage> findAllByProperty_IdInOrderBySortOrderAsc(Collection<String> ids);
    Optional<PropertyImage> findByIdAndProperty_Id(String id, String propertyId);

    @Query("select coalesce(max(i.sortOrder), -1) + 1 from PropertyImage i where i.property.id = :propertyId")
    int nextSortOrder(@Param("propertyId") String propertyId);
}
