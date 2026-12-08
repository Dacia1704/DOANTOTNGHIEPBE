package com.tamdaptit.rentalmanagement.property.dto.request;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.tamdaptit.rentalmanagement.rental.dto.request.StrictIntegerDeserializer;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public record UpdatePropertyRequest(
    @NotBlank @Size(max = 100) @Pattern(regexp = "(?sU).*[^\\s\\uFEFF].*")
    @JsonDeserialize(using = TextDeserializer.class) String name,
    @NotBlank @JsonDeserialize(using = TextDeserializer.class) String propertyTypeId,
    @Min(0) @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer totalFloors,
    @NotNull @JsonDeserialize(contentUsing = TextDeserializer.class) List<@NotBlank String> amenityIds
) {
    @JsonAnySetter
    public void rejectUnknown(String name, Object value) {
        throw new IllegalArgumentException("Trường không được hỗ trợ: " + name);
    }

    public static final class TextDeserializer extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return context.reportInputMismatch(String.class, "Giá trị phải là chuỗi JSON");
            }
            return parser.getString();
        }
    }
}
