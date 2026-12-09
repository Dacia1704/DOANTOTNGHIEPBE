package com.tamdaptit.rentalmanagement.property.controller;

import java.security.Principal;
import java.util.List;

import com.tamdaptit.rentalmanagement.common.dto.ApiResponse;
import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.property.dto.request.CreatePropertyRequest;
import com.tamdaptit.rentalmanagement.property.dto.request.PropertyLocationRequest;
import com.tamdaptit.rentalmanagement.property.dto.request.UpdatePropertyRequest;
import com.tamdaptit.rentalmanagement.property.dto.response.PropertyResponse;
import com.tamdaptit.rentalmanagement.property.service.PropertyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/properties")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
@PreAuthorize("hasRole('LANDLORD')")
@Tag(name = "Properties", description = "Quản lý cơ sở và đơn vị cho thuê")
public class PropertyController {
    PropertyService properties;

    @PostMapping
    @Operation(summary = "Tạo cơ sở và toàn bộ phòng trong một giao dịch")
    public ApiResponse<PropertyResponse> create(
        Principal principal,
        @RequestBody @Valid CreatePropertyRequest request
    ) {
        return ApiResponse.success("Tạo cơ sở cho thuê thành công", properties.create(principal.getName(), request));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Cập nhật tên, loại cơ sở, tổng số tầng và tiện ích chung")
    public ApiResponse<PropertyResponse> update(
        Principal principal,
        @PathVariable String id,
        @RequestBody @Valid UpdatePropertyRequest request
    ) {
        return ApiResponse.success(
            "Cập nhật cơ sở cho thuê thành công",
            properties.update(principal.getName(), id, request)
        );
    }

    @PutMapping("/{id}/location")
    @Operation(summary = "Cập nhật địa chỉ và vị trí bản đồ của cơ sở thuộc chủ trọ")
    public ApiResponse<PropertyResponse> updateLocation(
        Principal principal,
        @PathVariable String id,
        @RequestBody @Valid PropertyLocationRequest request
    ) {
        return ApiResponse
            .success("Cập nhật vị trí thành công", properties.updateLocation(principal.getName(), id, request));
    }

    @GetMapping("/mine")
    @Operation(summary = "Tìm cơ sở của chủ trọ theo tên hoặc địa chỉ")
    public ApiResponse<PageResponse<PropertyResponse>> mine(
        Principal principal,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "10") int size,
        @RequestParam(required = false) String keyword
    ) {
        return ApiResponse.success(
            "Lấy danh sách cơ sở thành công",
            properties.mine(principal.getName(), page, size, keyword)
        );
    }

    @GetMapping("/{id}")
    @Operation(summary = "Chi tiết cơ sở của chủ trọ")
    public ApiResponse<PropertyResponse> get(Principal principal, @PathVariable String id) {
        return ApiResponse.success("Lấy cơ sở thành công", properties.get(principal.getName(), id));
    }

    @PostMapping(value = "/{id}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Tải ảnh chung lên cơ sở cho thuê")
    public ApiResponse<List<PropertyResponse.PropertyImageResponse>> uploadImages(
        Principal principal,
        @PathVariable String id,
        @RequestParam("files") List<MultipartFile> files
    ) {
        return ApiResponse.success(
            "Tải ảnh chung của cơ sở thành công",
            properties.uploadImages(principal.getName(), id, files)
        );
    }

    @DeleteMapping("/{id}/images/{imageId}")
    @Operation(summary = "Xóa một ảnh chung của cơ sở cho thuê")
    public ApiResponse<Void> deleteImage(Principal principal, @PathVariable String id, @PathVariable String imageId) {
        properties.deleteImage(principal.getName(), id, imageId);
        return ApiResponse.success("Xóa ảnh chung của cơ sở thành công", null);
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Xóa cơ sở của chủ trọ khi đủ điều kiện")
    public ApiResponse<Void> delete(Principal principal, @PathVariable String id) {
        properties.delete(principal.getName(), id);
        return ApiResponse.success("Xóa cơ sở cho thuê thành công", null);
    }
}
