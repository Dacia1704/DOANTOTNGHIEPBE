package com.tamdaptit.rentalmanagement.property.service.impl;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.tamdaptit.rentalmanagement.address.repository.ProvinceRepository;
import com.tamdaptit.rentalmanagement.address.repository.WardRepository;
import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.common.exception.AppException;
import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.listing.repository.ListingRepository;
import com.tamdaptit.rentalmanagement.property.dto.request.CreatePropertyRequest;
import com.tamdaptit.rentalmanagement.property.dto.request.PropertyLocationRequest;
import com.tamdaptit.rentalmanagement.property.dto.request.UpdatePropertyRequest;
import com.tamdaptit.rentalmanagement.property.dto.response.PropertyResponse;
import com.tamdaptit.rentalmanagement.property.entity.Property;
import com.tamdaptit.rentalmanagement.property.entity.PropertyAmenity;
import com.tamdaptit.rentalmanagement.property.entity.PropertyImage;
import com.tamdaptit.rentalmanagement.property.entity.enums.PropertyRentalMode;
import com.tamdaptit.rentalmanagement.property.mapper.PropertyMapper;
import com.tamdaptit.rentalmanagement.property.repository.PropertyAmenityRepository;
import com.tamdaptit.rentalmanagement.property.repository.PropertyImageRepository;
import com.tamdaptit.rentalmanagement.property.repository.PropertyRepository;
import com.tamdaptit.rentalmanagement.property.repository.PropertyTypeRepository;
import com.tamdaptit.rentalmanagement.property.service.PropertyService;
import com.tamdaptit.rentalmanagement.property.service.RoomDefaultsResolver;
import com.tamdaptit.rentalmanagement.rental.service.impl.RentalAvailabilityService;
import com.tamdaptit.rentalmanagement.room.entity.Amenity;
import com.tamdaptit.rentalmanagement.room.entity.Room;
import com.tamdaptit.rentalmanagement.room.entity.RoomAmenity;
import com.tamdaptit.rentalmanagement.room.entity.RoomImage;
import com.tamdaptit.rentalmanagement.room.entity.enums.RoomRentalStatus;
import com.tamdaptit.rentalmanagement.room.mapper.RoomMapper;
import com.tamdaptit.rentalmanagement.room.repository.AmenityRepository;
import com.tamdaptit.rentalmanagement.room.repository.RoomAmenityRepository;
import com.tamdaptit.rentalmanagement.room.repository.RoomImageRepository;
import com.tamdaptit.rentalmanagement.room.repository.RoomRepository;
import com.tamdaptit.rentalmanagement.room.repository.RoomTypeRepository;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService.StoredImage;
import com.tamdaptit.rentalmanagement.storage.service.StorageFolder;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PropertyServiceImpl implements PropertyService {
    private static final int MAX_IMAGES_PER_UPLOAD = 10;

    private final PropertyRepository properties;
    private final PropertyTypeRepository propertyTypes;
    private final PropertyAmenityRepository propertyAmenities;
    private final PropertyImageRepository propertyImages;
    private final RoomRepository rooms;
    private final RoomTypeRepository roomTypes;
    private final RoomAmenityRepository roomAmenities;
    private final RoomImageRepository roomImages;
    private final AmenityRepository amenities;
    private final UserRepository users;
    private final ProvinceRepository provinces;
    private final WardRepository wards;
    private final PropertyMapper propertyMapper;
    private final RoomMapper roomMapper;
    private final RentalAvailabilityService booking;
    private final ListingRepository listings;
    private final FileStorageService storage;

    @Override
    @Transactional
    public PropertyResponse create(String userId, CreatePropertyRequest request) {
        validateCoordinates(request.latitude(), request.longitude());
        validateUnits(request);
        Property property = propertyMapper.toEntity(request);
        property.setName(request.name().trim());
        property.setAddressLine(request.addressLine().trim());
        property.setLandlord(users.findById(userId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND)));
        property.setPropertyType(
            propertyTypes.findById(request.propertyTypeId())
                .orElseThrow(() -> new AppException(ErrorCode.PROPERTY_TYPE_NOT_FOUND))
        );
        var province = provinces.findById(request.provinceId())
            .orElseThrow(() -> new AppException(ErrorCode.PROVINCE_NOT_FOUND));
        var ward = wards.findById(request.wardId()).orElseThrow(() -> new AppException(ErrorCode.WARD_NOT_FOUND));
        if (!ward.getProvince().getId().equals(province.getId())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Phường không thuộc tỉnh/thành đã chọn");
        }

        property.setProvince(province);
        property.setWard(ward);
        properties.save(property);
        findAmenities(request.amenityIds()).forEach(
            a -> propertyAmenities.save(
                PropertyAmenity.builder().property(property).amenity(a).build()
            )
        );
        for (var floor : request.floors()) {
            for (var item : floor.rooms()) {
                var values = RoomDefaultsResolver.resolve(request.defaultRoom(), item);
                Room room = propertyMapper.toRoom(values);
                room.setProperty(property);
                room.setRoomNumber(item.roomNumber().trim());
                room.setFloorNumber(floor.floorNumber());
                room.setRoomType(
                    roomTypes.findById(values.roomTypeId())
                        .orElseThrow(() -> new AppException(ErrorCode.ROOM_TYPE_NOT_FOUND))
                );
                rooms.save(room);
                findAmenities(item.amenityIds()).forEach(
                    a -> roomAmenities.save(
                        RoomAmenity.builder().room(room).amenity(a).build()
                    )
                );
            }
        }

        // Flush all constraints inside the transaction before returning the response.
        properties.flush();
        return response(property);
    }

    @Override
    @Transactional
    public PropertyResponse update(String userId, String id, UpdatePropertyRequest request) {
        Property property = findOwnedForUpdate(userId, id);
        var propertyType = propertyTypes.findById(request.propertyTypeId())
            .orElseThrow(() -> new AppException(ErrorCode.PROPERTY_TYPE_NOT_FOUND));
        var updatedAmenities = findAmenities(request.amenityIds());

        property.setName(request.name().trim());
        property.setPropertyType(propertyType);
        property.setTotalFloors(request.totalFloors());
        replaceAmenities(property, updatedAmenities);
        properties.flush();
        return response(property);
    }

    @Override
    @Transactional
    public PropertyResponse updateLocation(
        String userId,
        String id,
        PropertyLocationRequest request
    ) {
        Property property = findOwnedForUpdate(userId, id);

        validateCoordinates(request.latitude(), request.longitude());
        var province = provinces.findById(request.provinceId())
            .orElseThrow(() -> new AppException(ErrorCode.PROVINCE_NOT_FOUND));
        var ward = wards.findById(request.wardId()).orElseThrow(() -> new AppException(ErrorCode.WARD_NOT_FOUND));
        if (!ward.getProvince().getId().equals(province.getId())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Phường không thuộc tỉnh/thành đã chọn");
        }

        property.setProvince(province);
        property.setWard(ward);
        property.setAddressLine(request.addressLine().trim());
        property.setLatitude(request.latitude());
        property.setLongitude(request.longitude());
        properties.flush();
        return response(property);
    }

    private void validateCoordinates(BigDecimal latitude, BigDecimal longitude) {
        if (
            (latitude == null) != (longitude == null) ||
            (latitude != null &&
                    (latitude.abs().compareTo(BigDecimal.valueOf(90)) > 0 ||
                        longitude.abs().compareTo(BigDecimal.valueOf(180)) > 0))
        ) {
            throw new AppException(
                ErrorCode.INVALID_REQUEST,
                "Vĩ độ và kinh độ phải đi cùng nhau và nằm trong phạm vi hợp lệ"
            );
        }
    }

    private void validateUnits(CreatePropertyRequest request) {
        if (request.rentalMode() == null || request.floors() == null || request.floors().isEmpty()) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Cơ sở phải có đơn vị cho thuê và hình thức cho thuê");
        }

        Set<String> numbers = new HashSet<>();
        int count = 0;
        for (var floor : request.floors()) {
            if (
                floor == null ||
                    floor.rooms() == null ||
                    floor.rooms().isEmpty() ||
                (floor.floorNumber() != null && floor.floorNumber() < 0)
            ) {
                throw new AppException(ErrorCode.INVALID_REQUEST, "Tầng/phòng không hợp lệ");
            }
            if (request.rentalMode() == PropertyRentalMode.BY_ROOM && floor.floorNumber() == null) {
                throw new AppException(ErrorCode.INVALID_REQUEST, "Phải khai báo tầng của từng phòng (tầng trệt là 0)");
            }

            for (var room : floor.rooms()) {
                if (
                    room == null ||
                        room.roomNumber() == null ||
                        room.roomNumber().isBlank() ||
                    room.roomNumber().trim().length() > 30
                ) {
                    throw new AppException(ErrorCode.INVALID_REQUEST, "Số phòng không hợp lệ");
                }

                // MySQL's default collation compares room numbers case-insensitively.
                if (!numbers.add(room.roomNumber().trim().toLowerCase(Locale.ROOT))) {
                    throw new AppException(ErrorCode.DUPLICATE_ROOM_NUMBER);
                }

                RoomDefaultsResolver.resolve(request.defaultRoom(), room);
                count++;
            }
        }

        if (request.rentalMode() == PropertyRentalMode.WHOLE && count != 1) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "WHOLE phải có đúng một đơn vị cho thuê");
        }
    }

    @Override
    public PropertyResponse get(String userId, String id) {
        Property property = properties.findById(id).orElseThrow(() -> new AppException(ErrorCode.PROPERTY_NOT_FOUND));
        if (!property.getLandlord().getId().equals(userId)) {
            throw new AppException(ErrorCode.NOT_PROPERTY_OWNER);
        }

        return response(property);
    }

    @Override
    @Transactional
    public List<PropertyResponse.PropertyImageResponse> uploadImages(
        String userId,
        String id,
        List<MultipartFile> files
    ) {
        Property property = findOwnedForUpdate(userId, id);
        if (files == null || files.isEmpty() || files.size() > MAX_IMAGES_PER_UPLOAD) {
            throw new AppException(ErrorCode.IMAGE_TOO_MANY);
        }

        int sortOrder = propertyImages.nextSortOrder(id);
        var stored = storage.uploadAll(StorageFolder.forProperty(id), files);
        var publicIds = stored.stream().map(StoredImage::publicId).toList();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.deleteAll(publicIds);
                }
            }
        });

        var images = new ArrayList<PropertyImage>(stored.size());
        for (var file : stored) {
            images.add(
                PropertyImage.builder()
                    .property(property)
                    .url(file.url())
                    .publicId(file.publicId())
                    .sortOrder(sortOrder++)
                    .build()
            );
        }

        return propertyImages.saveAllAndFlush(images).stream()
            .map(propertyMapper::toImageResponse)
            .toList();
    }

    @Override
    @Transactional
    public void deleteImage(String userId, String id, String imageId) {
        findOwnedForUpdate(userId, id);
        var image = propertyImages.findByIdAndProperty_Id(imageId, id)
            .orElseThrow(() -> new AppException(ErrorCode.PROPERTY_IMAGE_NOT_FOUND));
        propertyImages.delete(image);

        String publicId = image.getPublicId();
        if (publicId != null && !publicId.isBlank()) {
            deleteStoredImagesAfterCommit(List.of(publicId));
        }
    }

    @Override
    @Transactional
    public void delete(String userId, String id) {
        findOwnedForUpdate(userId, id);
        if (listings.existsByProperty_Id(id)) {
            throw new AppException(ErrorCode.PROPERTY_IN_USE, "Cơ sở đã có tin đăng, không thể xóa");
        }

        var units = rooms.findByPropertyForUpdate(id);
        if (units.stream().anyMatch(room -> room.getRentalStatus() == RoomRentalStatus.RENTED)) {
            throw new AppException(ErrorCode.PROPERTY_IN_USE, "Cơ sở có phòng đang cho thuê, không thể xóa");
        }
        if (rooms.hasRentalHistory(id)) {
            throw new AppException(ErrorCode.PROPERTY_IN_USE, "Cơ sở có lịch sử thuê, không thể xóa");
        }

        var roomIds = units.stream().map(Room::getId).toList();
        var sharedImages = propertyImages.findAllByProperty_IdOrderBySortOrderAsc(id);
        var unitImages = roomIds.isEmpty() ? List.<RoomImage>of() : roomImages.findAllByRoomIds(roomIds);
        var publicIds = Stream.concat(
            sharedImages.stream().map(PropertyImage::getPublicId),
            unitImages.stream().map(RoomImage::getPublicId)
        ).filter(publicId -> publicId != null && !publicId.isBlank()).distinct().toList();

        try {
            rooms.deleteByProperty(id);
            properties.deleteById(id);
            properties.flush();
        } catch (DataIntegrityViolationException ex) {
            // The room foreign keys protect rental requests, agreements and reviews.
            throw new AppException(ErrorCode.PROPERTY_IN_USE);
        }

        if (!publicIds.isEmpty()) {
            deleteStoredImagesAfterCommit(publicIds);
        }
    }

    private void deleteStoredImagesAfterCommit(List<String> publicIds) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storage.deleteAll(publicIds);
            }
        });
    }

    @Override
    public PageResponse<PropertyResponse> mine(
        String userId,
        int page,
        int size
    ) {
        return mine(userId, page, size, null);
    }

    @Override
    public PageResponse<PropertyResponse> mine(String userId, int page, int size, String keyword) {
        if (page < 0 || size < 1 || size > 100) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        var pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        var result = keyword == null || keyword.isBlank()
            ? properties.findByLandlord_Id(userId, pageable)
            : properties.searchMine(
                userId,
                keyword.strip(),
                pageable.withSort(pageable.getSort().and(Sort.by("id")))
            );
        return PageResponse.<PropertyResponse>builder()
            .currentPage(result.getNumber())
            .pageSize(result.getSize())
            .totalPages(result.getTotalPages())
            .totalElements(result.getTotalElements())
            .data(result.getContent().stream().map(this::response).toList())
            .build();
    }

    private List<Amenity> findAmenities(List<String> ids) {
        if (ids == null) {
            return List.of();
        }

        return ids.stream()
            .distinct()
            .map(
                id -> amenities.findById(id)
                    .orElseThrow(() -> new AppException(ErrorCode.AMENITY_NOT_FOUND))
            )
            .toList();
    }

    private Property findOwnedForUpdate(String userId, String id) {
        Property property = properties.findLockedById(id)
            .orElseThrow(() -> new AppException(ErrorCode.PROPERTY_NOT_FOUND));
        if (!property.getLandlord().getId().equals(userId)) {
            throw new AppException(ErrorCode.NOT_PROPERTY_OWNER);
        }
        return property;
    }

    private void replaceAmenities(Property property, List<Amenity> desired) {
        var current = propertyAmenities.findAllByProperty_Id(property.getId());
        var currentIds = current.stream().map(link -> link.getAmenity().getId()).collect(Collectors.toSet());
        var desiredIds = desired.stream().map(Amenity::getId).collect(Collectors.toSet());

        propertyAmenities.deleteAll(
            current.stream().filter(link -> !desiredIds.contains(link.getAmenity().getId())).toList()
        );
        propertyAmenities.saveAll(
            desired.stream()
                .filter(amenity -> !currentIds.contains(amenity.getId()))
                .map(amenity -> PropertyAmenity.builder().property(property).amenity(amenity).build())
                .toList()
        );
    }

    private PropertyResponse response(Property property) {
        var units = rooms.findByProperty_IdOrderByRoomNumberAsc(property.getId());
        booking.enrich(units);
        var ids = units.stream().map(Room::getId).toList();
        var amenitiesByRoom = ids.isEmpty() ? Map.<String, List<RoomAmenity>>of()
            : roomAmenities.findAllWithAmenityByRoomIds(ids)
                .stream()
                .collect(Collectors.groupingBy(a -> a.getRoom().getId()));
        var imagesByRoom = ids.isEmpty() ? Map.<String, List<RoomImage>>of()
            : roomImages.findAllByRoomIds(ids).stream().collect(Collectors.groupingBy(i -> i.getRoom().getId()));
        var responses = units.stream()
            .map(
                r -> roomMapper.toResponse(
                    r,
                    amenitiesByRoom.getOrDefault(r.getId(), List.of()),
                    imagesByRoom.getOrDefault(r.getId(), List.of())
                )
            )
            .toList();
        return propertyMapper.toResponse(
            property,
            propertyAmenities.findAllByProperty_Id(property.getId()),
            propertyImages.findAllByProperty_IdOrderBySortOrderAsc(property.getId()),
            responses
        );
    }
}
