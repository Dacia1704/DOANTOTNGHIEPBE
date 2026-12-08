package com.tamdaptit.rentalmanagement.property.dto.request;

import java.util.List;

import com.tamdaptit.rentalmanagement.rental.dto.request.StrictIntegerDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;

public record CreateFloorRequest(
    @Min(0) @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer floorNumber,
    @NotEmpty List<@NotNull @Valid CreateRoomItemRequest> rooms
) {}
