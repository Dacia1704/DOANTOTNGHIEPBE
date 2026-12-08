package com.tamdaptit.rentalmanagement.room.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.tamdaptit.rentalmanagement.room.entity.Room;
import com.tamdaptit.rentalmanagement.room.entity.enums.RoomRentalStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface RoomRepository extends JpaRepository<Room, String> {
    boolean existsByIdAndProperty_Id(String id, String propertyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000"))
    @Query("select r from Room r where r.id = :roomId")
    Optional<Room> findByIdForUpdate(@Param("roomId") String roomId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000"))
    @Query("select r from Room r where r.property.id = :propertyId order by r.id")
    List<Room> findByPropertyForUpdate(@Param("propertyId") String propertyId);

    @Query("""
        select count(r) > 0 from Room r
        where r.property.id = :propertyId
          and (exists (select rr.id from RentalRequest rr where rr.room = r)
            or exists (select ra.id from RentalAgreement ra where ra.room = r)
            or exists (select review.id from RoomReview review where review.room = r))
        """)
    boolean hasRentalHistory(@Param("propertyId") String propertyId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Room r where r.property.id = :propertyId")
    void deleteByProperty(@Param("propertyId") String propertyId);

    List<Room> findByProperty_IdOrderByRoomNumberAsc(String propertyId);

    boolean existsByProperty_IdAndRoomNumberAndIdNot(
        String propertyId,
        String roomNumber,
        String id
    );

    long countByProperty_Id(String propertyId);

    boolean existsByProperty_IdAndRentalStatus(String propertyId, RoomRentalStatus status);

    @EntityGraph(attributePaths = { "roomType", "property", "property.province", "property.ward" })
    List<Room> findAllByProperty_IdIn(Collection<String> propertyIds);

    boolean existsByRoomType_Id(String roomTypeId);

    @EntityGraph(attributePaths = { "roomType", "property", "property.province", "property.ward" })
    @Query("""
        select r from Room r join r.roomType rt
        where r.property.landlord.id = :ownerId
          and (:propertyId is null or r.property.id = :propertyId)
          and (:keyword = ''
            or locate(lower(:keyword), lower(r.roomNumber)) > 0
            or locate(lower(:keyword), lower(concat(
                case when r.roomNumber = 'LEGACY' then 'Đơn vị cho thuê' else r.roomNumber end,
                ' ', rt.name))) > 0)
        """)
    Page<Room> searchMine(
        @Param("ownerId") String ownerId,
        @Param("propertyId") String propertyId,
        @Param("keyword") String keyword,
        Pageable pageable
    );

    @Query("""
            select r from Room r join fetch r.roomType join fetch r.property p join fetch p.province join fetch p.ward
            where (:ownerId is null or r.property.landlord.id = :ownerId)
              and (:typeId is null or r.roomType.id = :typeId)
              and (:provinceId is null or r.property.province.id = :provinceId)
              and (:wardId is null or r.property.ward.id = :wardId)
              and (:status is null or r.rentalStatus = :status)
              and (:minPrice is null or r.price >= :minPrice)
              and (:maxPrice is null or r.price <= :maxPrice)
            """)
    Page<Room> search(
        @Param("ownerId") String ownerId,
        @Param("typeId") String typeId,
        @Param("provinceId") String provinceId,
        @Param("wardId") String wardId,
        @Param("status") RoomRentalStatus status,
        @Param("minPrice") BigDecimal minPrice,
        @Param("maxPrice") BigDecimal maxPrice,
        Pageable pageable
    );

    @Query("""
            select r from Room r join fetch r.roomType join fetch r.property p join fetch p.province join fetch p.ward
            where (:ownerId is null or r.property.landlord.id = :ownerId)
              and (:typeId is null or r.roomType.id = :typeId)
              and (:provinceId is null or r.property.province.id = :provinceId)
              and (:wardId is null or r.property.ward.id = :wardId)
              and (:status is null or r.rentalStatus = :status)
              and (:minPrice is null or r.price >= :minPrice)
              and (:maxPrice is null or r.price <= :maxPrice)
              and (select count(distinct ra.amenity.id) from RoomAmenity ra
                   where ra.room.id = r.id and ra.amenity.id in :amenityIds) = :amenityCount
            """)
    Page<Room> searchWithAmenities(
        @Param("ownerId") String ownerId,
        @Param("typeId") String typeId,
        @Param("provinceId") String provinceId,
        @Param("wardId") String wardId,
        @Param("status") RoomRentalStatus status,
        @Param("minPrice") BigDecimal minPrice,
        @Param("maxPrice") BigDecimal maxPrice,
        @Param("amenityIds") List<String> amenityIds,
        @Param("amenityCount") long amenityCount,
        Pageable pageable
    );

    @Query("""
            select r from Room r join fetch r.roomType join fetch r.property p join fetch p.province join fetch p.ward
            where (:ownerId is null or r.property.landlord.id = :ownerId)
              and (:typeName is null or lower(r.roomType.name) = lower(:typeName))
              and (:provinceId is null or r.property.province.id = :provinceId)
              and (:wardId is null or r.property.ward.id = :wardId)
              and (:status is null or r.rentalStatus = :status)
              and (:minPrice is null or r.price >= :minPrice)
              and (:maxPrice is null or r.price <= :maxPrice)
              and (select count(distinct lower(ra.amenity.name)) from RoomAmenity ra
                   where ra.room.id = r.id and lower(ra.amenity.name) in :amenityNames) = :amenityCount
            """)
    Page<Room> searchWithAmenityNames(
        @Param("ownerId") String ownerId,
        @Param("typeName") String typeName,
        @Param("provinceId") String provinceId,
        @Param("wardId") String wardId,
        @Param("status") RoomRentalStatus status,
        @Param("minPrice") BigDecimal minPrice,
        @Param("maxPrice") BigDecimal maxPrice,
        @Param("amenityNames") List<String> amenityNames,
        @Param("amenityCount") long amenityCount,
        Pageable pageable
    );

    @Query("""
            select r from Room r join fetch r.roomType join fetch r.property p join fetch p.province join fetch p.ward
            where (:ownerId is null or r.property.landlord.id = :ownerId)
              and (:typeName is null or lower(r.roomType.name) = lower(:typeName))
              and (:provinceId is null or r.property.province.id = :provinceId)
              and (:wardId is null or r.property.ward.id = :wardId)
              and (:status is null or r.rentalStatus = :status)
              and (:minPrice is null or r.price >= :minPrice)
              and (:maxPrice is null or r.price <= :maxPrice)
            """)
    Page<Room> searchByTypeName(
        @Param("ownerId") String ownerId,
        @Param("typeName") String typeName,
        @Param("provinceId") String provinceId,
        @Param("wardId") String wardId,
        @Param("status") RoomRentalStatus status,
        @Param("minPrice") BigDecimal minPrice,
        @Param("maxPrice") BigDecimal maxPrice,
        Pageable pageable
    );

    @Query(
        "select r from Room r join fetch r.roomType join fetch r.property p join fetch p.province join fetch p.ward where r.id = :id"
    )
    Optional<Room> findDetailedById(@Param("id") String id);

    @Query("""
            select r from Room r
            join fetch r.property p join fetch p.province
            join fetch p.ward
            where r.roomType.id = :roomTypeId
            order by r.createdAt desc
            """)
    List<Room> findAllForRoomType(@Param("roomTypeId") String roomTypeId);

    @Query(
        "select r from Room r join fetch r.property p join fetch p.province join fetch p.ward where p.landlord.id = :landlordId"
    )
    List<Room> findAllForCategories(@Param("landlordId") String landlordId);
}
