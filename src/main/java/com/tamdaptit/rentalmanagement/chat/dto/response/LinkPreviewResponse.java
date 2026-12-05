package com.tamdaptit.rentalmanagement.chat.dto.response;

import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class LinkPreviewResponse {
    String url;
    String title;
    String description;
    String image;
    String host;
}
