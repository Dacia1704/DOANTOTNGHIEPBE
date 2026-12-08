package com.tamdaptit.rentalmanagement.room.service.impl;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.common.exception.AppException;
import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import com.tamdaptit.rentalmanagement.property.entity.enums.PropertyRentalMode;
import com.tamdaptit.rentalmanagement.property.repository.PropertyRepository;
import com.tamdaptit.rentalmanagement.rental.repository.RentalAgreementRepository;
import com.tamdaptit.rentalmanagement.rental.service.impl.RentalAvailabilityService;
import com.tamdaptit.rentalmanagement.room.dto.request.RoomRequest;
import com.tamdaptit.rentalmanagement.room.dto.response.RoomResponse;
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
import com.tamdaptit.rentalmanagement.room.service.RoomService;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService;
import com.tamdaptit.rentalmanagement.storage.service.StorageFolder;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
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
public class RoomServiceImpl implements RoomService {
    private final RoomRepository rooms;
    private final RoomMapper roomMapper;
    private final RoomTypeRepository types;
    private final AmenityRepository amenities;
    private final RoomAmenityRepository roomAmenities;
    private final RoomImageRepository images;
    private final PropertyRepository properties;
    private final FileStorageService storage;
    private final RentalAvailabilityService booking;
    private final RentalAgreementRepository agreements;

    @Override
    public PageResponse<RoomResponse> search(
        int page,
        int size,
        String typeName,
        String provinceId,
        String wardId,
        RoomRentalStatus status,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        List<String> amenityNames
    ) {
        return searchForOwner(null, page, size, typeName, provinceId, wardId, status, minPrice, maxPrice, amenityNames);
    }

    @Override
    public PageResponse<RoomResponse> searchMine(
        String userId,
        int page,
        int size,
        String typeName,
        String provinceId,
        String wardId,
        RoomRentalStatus status,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        List<String> amenityNames
    ) {
        return searchForOwner(
            userId,
            page,
            size,
            typeName,
            provinceId,
            wardId,
            status,
            minPrice,
            maxPrice,
            amenityNames
        );
    }

    private PageResponse<RoomResponse> searchForOwner(
        String ownerId,
        int page,
        int size,
        String typeName,
        String provinceId,
        String wardId,
        RoomRentalStatus status,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        List<String> amenityNames
    ) {
        validatePage(page, size);
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "minPrice không được lớn hơn maxPrice");
        }

        List<String> selectedAmenityNames = amenityNames == null ? List.of()
            : amenityNames.stream()
                .filter(name -> name != null && !name.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        var pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        var result = selectedAmenityNames.isEmpty()
            ? rooms.searchByTypeName(ownerId, typeName, provinceId, wardId, status, minPrice, maxPrice, pageable)
            : rooms.searchWithAmenityNames(
                ownerId,
                typeName,
                provinceId,
                wardId,
                status,
                minPrice,
                maxPrice,
                selectedAmenityNames.stream().map(String::toLowerCase).toList(),
                selectedAmenityNames.size(),
                pageable
            );
        return page(result);
    }

    @Override
    public PageResponse<RoomResponse> searchByIds(
        int page,
        int size,
        String typeId,
        String provinceId,
        String wardId,
        RoomRentalStatus status,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        List<String> amenityIds
    ) {
        validatePage(page, size);
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "minPrice không được lớn hơn maxPrice");
        }

        List<String> selectedIds = amenityIds == null ? List.of()
            : amenityIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        var pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        var result = selectedIds.isEmpty()
            ? rooms.search(null, typeId, provinceId, wardId, status, minPrice, maxPrice, pageable)
            : rooms.searchWithAmenities(
                null,
                typeId,
                provinceId,
                wardId,
                status,
                minPrice,
                maxPrice,
                selectedIds,
                selectedIds.size(),
                pageable
            );
        return page(result);
    }

    @Override
    public PageResponse<RoomResponse> mine(
        String userId,
        int page,
        int size
    ) {
        validatePage(page, size);
        return page(
            rooms.search(
                userId,
                null,
                null,
                null,
                null,
                null,
                null,
                PageRequest.of(page, size, Sort.by("createdAt").descending())
            )
        );
    }

    @Override
    public PageResponse<RoomResponse> mine(String userId, int page, int size, String keyword, String propertyId) {
        String query = keyword == null ? "" : keyword.strip();
        String scope = propertyId == null || propertyId.isBlank() ? null : propertyId.strip();
        if (query.isEmpty() && scope == null) {
            return mine(userId, page, size);
        }

        validatePage(page, size);
        var pageable = PageRequest.of(page, size, Sort.by("createdAt").descending().and(Sort.by("id")));
        return page(rooms.searchMine(userId, scope, query, pageable));
    }

    @Override
    public RoomResponse get(String userId, String id) {
        return responses(List.of(owned(userId, id))).get(0);
    }

    @Override
    public RoomResponse getForAdmin(String id) {
        return responses(List.of(find(id))).get(0);
    }

    @Override
    @Transactional
    public RoomResponse create(
        String userId,
        RoomRequest request,
        List<MultipartFile> files
    ) {
        Room room = new Room();
        var property = properties.findLockedById(request.propertyId())
            .orElseThrow(() -> new AppException(ErrorCode.PROPERTY_NOT_FOUND));
        if (!property.getLandlord().getId().equals(userId)) {
            throw new AppException(ErrorCode.NOT_PROPERTY_OWNER);
        }

        if (property.getRentalMode() == PropertyRentalMode.WHOLE) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "WHOLE đã có một đơn vị cho thuê");
        }

        room.setProperty(property);
        apply(room, request);
        rooms.saveAndFlush(room);
        setAmenities(room, request.amenityIds());
        if (files != null && !files.isEmpty()) {
            if (files.size() > 10) {
                throw new AppException(ErrorCode.IMAGE_TOO_MANY);
            }

            var stored = storage.uploadAll(StorageFolder.forRoom(room.getId()), files);
            var order = new AtomicInteger(0);
            stored.forEach(
                file -> images.save(
                    RoomImage.builder()
                        .room(room)
                        .url(file.url())
                        .publicId(file.publicId())
                        .sortOrder(order.getAndIncrement())
                        .build()
                )
            );
        }

        return responses(List.of(room)).get(0);
    }

    @Override
    @Transactional
    public RoomResponse update(
        String userId,
        String id,
        RoomRequest request
    ) {
        Room room = rooms.findByIdForUpdate(id).orElseThrow(() -> new AppException(ErrorCode.ROOM_NOT_FOUND));
        if (!room.getProperty().getLandlord().getId().equals(userId)) {
            throw new AppException(ErrorCode.NOT_ROOM_OWNER);
        }

        if (
            request.rentalStatus() != null &&
                request.rentalStatus() != room.getRentalStatus() &&
            agreements.existsByRoom_IdAndStatusIn(id, agreements.OCCUPIED)
        ) {
            throw new AppException(
                ErrorCode.ROOM_UNAVAILABLE,
                "Hãy xử lý hợp đồng và bàn giao trước khi đổi trạng thái phòng"
            );
        }

        properties.findLockedById(room.getProperty().getId()).orElseThrow();
        apply(room, request);
        setAmenities(room, request.amenityIds());
        return responses(List.of(room)).get(0);
    }

    @Override
    @Transactional
    public void delete(String userId, String id) {
        Room room = rooms.findByIdForUpdate(id).orElseThrow(() -> new AppException(ErrorCode.ROOM_NOT_FOUND));
        if (!room.getProperty().getLandlord().getId().equals(userId)) {
            throw new AppException(ErrorCode.NOT_ROOM_OWNER);
        }

        if (agreements.existsByRoom_IdAndStatusIn(id, agreements.OCCUPIED)) {
            throw new AppException(ErrorCode.ROOM_UNAVAILABLE);
        }

        if (agreements.existsByRoom_Id(id)) {
            throw new AppException(ErrorCode.ROOM_HAS_RENTAL_HISTORY);
        }

        var property = properties.findLockedById(room.getProperty().getId()).orElseThrow();
        if (rooms.countByProperty_Id(property.getId()) <= 1) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Cơ sở phải có ít nhất một đơn vị cho thuê");
        }

        rooms.delete(room);
        TransactionSynchronizationManager.registerSynchronization(
            new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    storage.deleteByPrefix(StorageFolder.forRoom(id));
                }
            }
        );
    }

    @Override
    @Transactional
    public List<RoomResponse.RoomImageResponse> uploadImages(
        String userId,
        String id,
        List<MultipartFile> files
    ) {
        Room room = owned(userId, id);
        if (files == null || files.isEmpty() || files.size() > 10) {
            throw new AppException(ErrorCode.IMAGE_TOO_MANY);
        }

        var stored = storage.uploadAll(StorageFolder.forRoom(id), files);
        var order = new AtomicInteger(images.findAllByRoom_IdOrderBySortOrderAsc(id).size());
        return stored.stream()
            .map(
                file -> images.save(
                    RoomImage.builder()
                        .room(room)
                        .url(file.url())
                        .publicId(file.publicId())
                        .sortOrder(order.getAndIncrement())
                        .build()
                )
            )
            .map(roomMapper::toImageResponse)
            .toList();
    }

    @Override
    @Transactional
    public void deleteImage(
        String userId,
        String id,
        String imageId
    ) {
        owned(userId, id);
        RoomImage image = images.findById(imageId)
            .filter(i -> i.getRoom().getId().equals(id))
            .orElseThrow(() -> new AppException(ErrorCode.ROOM_IMAGE_NOT_FOUND));
        images.delete(image);
        if (image.getPublicId() != null) {
            storage.delete(image.getPublicId());
        }
    }

    private Room find(String id) {
        return rooms.findDetailedById(id).orElseThrow(() -> new AppException(ErrorCode.ROOM_NOT_FOUND));
    }

    private Room owned(String userId, String id) {
        Room room = find(id);
        if (!room.getProperty().getLandlord().getId().equals(userId)) {
            throw new AppException(ErrorCode.NOT_ROOM_OWNER);
        }

        return room;
    }

    private void apply(Room room, RoomRequest request) {
        if (!room.getProperty().getId().equals(request.propertyId())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Không được chuyển phòng sang cơ sở khác");
        }
        if (room.getProperty().getRentalMode() == PropertyRentalMode.BY_ROOM && request.floorNumber() == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Phải khai báo tầng của phòng (tầng trệt là 0)");
        }

        String number = request.roomNumber().trim();
        if (
            rooms.existsByProperty_IdAndRoomNumberAndIdNot(
                request.propertyId(),
                number,
                room.getId() == null ? "" : room.getId()
            )
        ) {
            throw new AppException(ErrorCode.DUPLICATE_ROOM_NUMBER);
        }

        roomMapper.updateFromRequest(request, room);
        room.setRoomType(
            types.findById(request.roomTypeId()).orElseThrow(() -> new AppException(ErrorCode.ROOM_TYPE_NOT_FOUND))
        );
        room.setRoomNumber(number);
    }

    private void setAmenities(Room room, List<String> ids) {
        roomAmenities.deleteAll(roomAmenities.findAllByRoom_Id(room.getId()));
        roomAmenities.flush();
        if (ids == null) {
            return;
        }

        ids.stream()
            .distinct()
            .map(id -> amenities.findById(id).orElseThrow(() -> new AppException(ErrorCode.AMENITY_NOT_FOUND)))
            .forEach(amenity -> roomAmenities.save(RoomAmenity.builder().room(room).amenity(amenity).build()));
    }

    private PageResponse<RoomResponse> page(Page<Room> p) {
        return PageResponse.<RoomResponse>builder()
            .currentPage(p.getNumber())
            .pageSize(p.getSize())
            .totalPages(p.getTotalPages())
            .totalElements(p.getTotalElements())
            .data(responses(p.getContent()))
            .build();
    }

    private List<RoomResponse> responses(List<Room> roomList) {
        if (roomList.isEmpty()) {
            return List.of();
        }

        booking.enrich(roomList);
        var ids = roomList.stream().map(Room::getId).toList();
        var amenitiesByRoom = roomAmenities.findAllWithAmenityByRoomIds(ids)
            .stream()
            .collect(
                Collectors.groupingBy(a -> a.getRoom().getId())
            );
        var imagesByRoom = images.findAllByRoomIds(ids)
            .stream()
            .collect(
                Collectors.groupingBy(i -> i.getRoom().getId())
            );
        return roomList.stream()
            .map(
                room -> roomMapper.toResponse(
                    room,
                    amenitiesByRoom.getOrDefault(room.getId(), List.of()),
                    imagesByRoom.getOrDefault(room.getId(), List.of())
                )
            )
            .toList();
    }

    private void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "page phải >= 0 và size từ 1 đến 100");
        }
    }
}
