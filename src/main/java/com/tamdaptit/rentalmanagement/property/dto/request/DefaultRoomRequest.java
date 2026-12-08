package com.tamdaptit.rentalmanagement.property.dto.request;

import java.math.BigDecimal;

import com.tamdaptit.rentalmanagement.rental.dto.request.StrictIntegerDeserializer;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import tools.jackson.databind.annotation.JsonDeserialize;

public record DefaultRoomRequest(
    String roomTypeId,
    @DecimalMin(value = "0", inclusive = false) BigDecimal price,
    @DecimalMin("0") BigDecimal electricityPrice,
    @DecimalMin("0") BigDecimal waterPrice,
    @DecimalMin("0") BigDecimal serviceFee,
    @DecimalMin("0") BigDecimal defaultDeposit,
    @DecimalMin(value = "0", inclusive = false) BigDecimal areaM2,
    @Min(1) @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer maxOccupants
) {}
