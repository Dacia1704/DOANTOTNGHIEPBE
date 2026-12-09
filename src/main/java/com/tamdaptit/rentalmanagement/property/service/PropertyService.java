package com.tamdaptit.rentalmanagement.property.service;

import java.util.List;

import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.property.dto.request.CreatePropertyRequest;
import com.tamdaptit.rentalmanagement.property.dto.request.PropertyLocationRequest;
import com.tamdaptit.rentalmanagement.property.dto.request.UpdatePropertyRequest;
import com.tamdaptit.rentalmanagement.property.dto.response.PropertyResponse;
import org.springframework.web.multipart.MultipartFile;

public interface PropertyService {
    PropertyResponse create(String userId, CreatePropertyRequest request);

    PropertyResponse update(String userId, String id, UpdatePropertyRequest request);

    PropertyResponse updateLocation(
        String userId,
        String id,
        PropertyLocationRequest request
    );

    PropertyResponse get(String userId, String id);

    List<PropertyResponse.PropertyImageResponse> uploadImages(String userId, String id, List<MultipartFile> files);

    void deleteImage(String userId, String id, String imageId);

    void delete(String userId, String id);

    PageResponse<PropertyResponse> mine(
        String userId,
        int page,
        int size
    );

    PageResponse<PropertyResponse> mine(String userId, int page, int size, String keyword);
}
