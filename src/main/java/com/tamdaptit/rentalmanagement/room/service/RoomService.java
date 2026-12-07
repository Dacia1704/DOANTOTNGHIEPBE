package com.tamdaptit.rentalmanagement.room.service;

import java.math.BigDecimal;
import java.util.List;

import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.room.dto.request.RoomRequest;
import com.tamdaptit.rentalmanagement.room.dto.response.RoomResponse;
import com.tamdaptit.rentalmanagement.room.entity.enums.RoomRentalStatus;
import org.springframework.web.multipart.MultipartFile;

public interface RoomService {
    PageResponse<RoomResponse> search(
        int page,
        int size,
        String typeName,
        String provinceId,
        String wardId,
        RoomRentalStatus status,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        List<String> amenityNames
    );

    PageResponse<RoomResponse> searchMine(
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
    );

    PageResponse<RoomResponse> searchByIds(
        int page,
        int size,
        String typeId,
        String provinceId,
        String wardId,
        RoomRentalStatus status,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        List<String> amenityIds
    );

    PageResponse<RoomResponse> mine(
        String userId,
        int page,
        int size
    );

    PageResponse<RoomResponse> mine(String userId, int page, int size, String keyword, String propertyId);

    RoomResponse get(String userId, String id);

    RoomResponse getForAdmin(String id);

    RoomResponse create(
        String userId,
        RoomRequest request,
        List<MultipartFile> files
    );

    RoomResponse update(
        String userId,
        String id,
        RoomRequest request
    );

    void delete(String userId, String id);

    List<RoomResponse.RoomImageResponse> uploadImages(
        String userId,
        String id,
        List<MultipartFile> files
    );

    void deleteImage(
        String userId,
        String id,
        String imageId
    );
}
