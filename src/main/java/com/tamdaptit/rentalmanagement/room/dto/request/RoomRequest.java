package com.tamdaptit.rentalmanagement.room.dto.request;

import java.math.BigDecimal;
import java.util.List;

import com.tamdaptit.rentalmanagement.rental.dto.request.StrictIntegerDeserializer;
import com.tamdaptit.rentalmanagement.room.entity.enums.RoomRentalStatus;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

public record RoomRequest(
    @NotBlank String roomTypeId,
    @NotNull @DecimalMin(value = "0.0", inclusive = false) BigDecimal price,
    @NotNull(message = "Phải khai báo giá điện") @DecimalMin("0.0") BigDecimal electricityPrice,
    @NotNull(message = "Phải khai báo giá nước") @DecimalMin("0.0") BigDecimal waterPrice,
    @NotNull(message = "Phải khai báo phí dịch vụ") @DecimalMin("0.0") BigDecimal serviceFee,
    @NotNull(message = "Phải khai báo tiền cọc") @DecimalMin("0.0") BigDecimal defaultDeposit,
    @NotNull @DecimalMin(value = "0.0", inclusive = false) BigDecimal areaM2,
    @NotNull @Min(1) @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer maxOccupants,
    @NotBlank String propertyId,
    @NotBlank @Size(max = 30) String roomNumber,
    @Min(0) @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer floorNumber,
    @NotNull(message = "Phải khai báo trạng thái phòng") RoomRentalStatus rentalStatus,
    @NotNull(message = "Phải gửi danh sách tiện ích phòng") List<@NotBlank String> amenityIds
) {}
