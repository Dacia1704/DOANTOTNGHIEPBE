package com.tamdaptit.rentalmanagement;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import com.tamdaptit.rentalmanagement.common.exception.GlobalExceptionHandler;
import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.property.controller.PropertyController;
import com.tamdaptit.rentalmanagement.property.entity.Property;
import com.tamdaptit.rentalmanagement.property.entity.PropertyImage;
import com.tamdaptit.rentalmanagement.property.entity.enums.PropertyRentalMode;
import com.tamdaptit.rentalmanagement.property.mapper.PropertyMapper;
import com.tamdaptit.rentalmanagement.property.repository.PropertyImageRepository;
import com.tamdaptit.rentalmanagement.property.repository.PropertyRepository;
import com.tamdaptit.rentalmanagement.property.service.impl.PropertyServiceImpl;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService;
import com.tamdaptit.rentalmanagement.storage.service.FileStorageService.StoredImage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PropertyImageUploadTest {
    @Mock PropertyRepository properties;
    @Mock PropertyImageRepository propertyImages;
    @Mock FileStorageService storage;
    @Spy PropertyMapper propertyMapper = Mappers.getMapper(PropertyMapper.class);
    @InjectMocks PropertyServiceImpl service;

    private final Property property = Property.builder()
        .id("property-1")
        .landlord(User.builder().id("owner").build())
        .rentalMode(PropertyRentalMode.BY_ROOM)
        .build();

    private final MockMultipartFile facade = new MockMultipartFile("files", "facade.jpg", "image/jpeg", new byte[] {1});
    private final MockMultipartFile yard = new MockMultipartFile("files", "yard.png", "image/png", new byte[] {2});

    @BeforeEach
    void startSynchronization() {
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void clearSynchronization() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void multipartUploadAppendsSharedImagesInRequestOrder() throws Exception {
        when(properties.findLockedById(property.getId())).thenReturn(Optional.of(property));
        when(propertyImages.nextSortOrder(property.getId())).thenReturn(6);
        when(storage.uploadAll("properties/property-1", List.of(facade, yard))).thenReturn(
            List.of(
                new StoredImage("https://example.com/facade.jpg", "facade"),
                new StoredImage("https://example.com/yard.png", "yard")
            )
        );
        when(propertyImages.saveAllAndFlush(anyList())).thenAnswer(invocation -> {
            List<PropertyImage> images = invocation.getArgument(0);
            for (PropertyImage image : images) {
                org.junit.jupiter.api.Assertions.assertSame(property, image.getProperty());
                image.setId(UUID.randomUUID().toString());
                image.setCreatedAt(LocalDateTime.of(2026, 12, 9, 10, 0));
            }
            return images;
        });

        MockMvcBuilders.standaloneSetup(new PropertyController(service)).build()
            .perform(multipart("/api/properties/{id}/images", property.getId())
                .file(facade).file(yard).principal(() -> "owner"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].id").isNotEmpty())
            .andExpect(jsonPath("$.data[0].url").value("https://example.com/facade.jpg"))
            .andExpect(jsonPath("$.data[0].sortOrder").value(6))
            .andExpect(jsonPath("$.data[0].createdAt").isNotEmpty())
            .andExpect(jsonPath("$.data[0].publicId").doesNotExist())
            .andExpect(jsonPath("$.data[1].url").value("https://example.com/yard.png"))
            .andExpect(jsonPath("$.data[1].sortOrder").value(7));

        completeTransaction(TransactionSynchronization.STATUS_COMMITTED);
        verify(storage).uploadAll("properties/property-1", List.of(facade, yard));
        verifyNoMoreInteractions(storage);
    }

    @Test
    void rejectsUploadFromAnotherLandlordBeforeCallingStorage() throws Exception {
        when(properties.findLockedById(property.getId())).thenReturn(Optional.of(property));

        MockMvcBuilders.standaloneSetup(new PropertyController(service))
            .setControllerAdvice(new GlobalExceptionHandler()).build()
            .perform(multipart("/api/properties/{id}/images", property.getId())
                .file(facade).principal(() -> "another-landlord"))
            .andExpect(status().isForbidden());

        verifyNoInteractions(propertyImages, storage);
    }

    @Test
    void rejectsMoreThanTenFilesBeforeCallingStorage() {
        when(properties.findLockedById(property.getId())).thenReturn(Optional.of(property));

        assertError(ErrorCode.IMAGE_TOO_MANY, () ->
            service.uploadImages("owner", property.getId(), Collections.nCopies(11, facade))
        );
        verifyNoInteractions(propertyImages, storage);
    }

    @Test
    void removesUploadedFilesIfSavingImagesFails() {
        when(properties.findLockedById(property.getId())).thenReturn(Optional.of(property));
        when(storage.uploadAll("properties/property-1", List.of(facade)))
            .thenReturn(List.of(new StoredImage("https://example.com/facade.jpg", "facade")));
        when(propertyImages.saveAllAndFlush(anyList())).thenThrow(new DataIntegrityViolationException("Failed to save"));

        assertThrows(DataIntegrityViolationException.class, () -> service.uploadImages("owner", property.getId(), List.of(facade)));
        completeTransaction(TransactionSynchronization.STATUS_ROLLED_BACK);
        verify(storage).deleteAll(List.of("facade"));
    }

    @Test
    void deletesSharedPhotoAndCleansStorageAfterCommit() throws Exception {
        PropertyImage image = PropertyImage.builder().id("image-1").property(property).publicId("facade").build();
        when(properties.findLockedById(property.getId())).thenReturn(Optional.of(property));
        when(propertyImages.findByIdAndProperty_Id(image.getId(), property.getId())).thenReturn(Optional.of(image));

        MockMvcBuilders.standaloneSetup(new PropertyController(service)).build()
            .perform(delete("/api/properties/{id}/images/{imageId}", property.getId(), image.getId())
                .principal(() -> "owner"))
            .andExpect(status().isOk());

        verify(propertyImages).delete(image);
        verifyNoInteractions(storage);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(storage).deleteAll(List.of("facade"));
    }

    @Test
    void cannotDeleteSharedPhotoOutsideItsProperty() {
        when(properties.findLockedById(property.getId())).thenReturn(Optional.of(property));

        assertError(ErrorCode.PROPERTY_IMAGE_NOT_FOUND, () -> service.deleteImage("owner", property.getId(), "foreign"));
        verifyNoInteractions(storage);
    }

    private void completeTransaction(int status) {
        TransactionSynchronizationManager.getSynchronizations().forEach(callback -> callback.afterCompletion(status));
    }
}
