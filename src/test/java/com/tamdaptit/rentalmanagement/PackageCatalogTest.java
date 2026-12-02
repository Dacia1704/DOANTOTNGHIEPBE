package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.subscription.dto.request.*;
import com.tamdaptit.rentalmanagement.subscription.entity.*;
import com.tamdaptit.rentalmanagement.subscription.mapper.*;
import com.tamdaptit.rentalmanagement.subscription.repository.*;
import com.tamdaptit.rentalmanagement.subscription.service.impl.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mapstruct.factory.Mappers;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.List;

import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PackageCatalogTest {
    @Mock ServicePackageRepository packages;
    @Mock ServicePackagePriceRepository prices;
    @Mock BoostServicePackageRepository boosts;

    @Test
    void normalizesAndPersistsServicePackage() {
        when(packages.saveAndFlush(any(ServicePackage.class))).thenAnswer(call -> call.getArgument(0));
        var response = service().create(new ServicePackageRequest(" pro ", " Pro ", 5, 2, 1, 0, true, true));
        assertThat(response.code()).isEqualTo("PRO");
        assertThat(response.name()).isEqualTo("Pro");
    }

    @Test
    void rejectsDuplicateCodeBeforeWriting() {
        when(packages.existsByCodeIgnoreCase("PRO")).thenReturn(true);
        assertError(SERVICE_PACKAGE_CODE_EXISTS, () -> service().create(
                new ServicePackageRequest(" pro ", "Pro", 5, 2, 1, 0, true, true)));
        verify(packages, never()).saveAndFlush(any());
    }

    @Test
    void rejectsSlotsAboveListingLimit() {
        assertError(INVALID_SERVICE_PACKAGE, () -> service().create(
                new ServicePackageRequest("PRO", "Pro", 2, 2, 1, 0, true, true)));
    }

    @Test
    void keepsFreePackageActiveAndDisallowsPriceOptions() {
        when(packages.findById("free")).thenReturn(Optional.of(
                ServicePackage.builder().code("FREE").active(true).build()));
        assertError(DEFAULT_SERVICE_PACKAGE_PROTECTED, () -> service().setActive("free", false));
        assertError(DEFAULT_SERVICE_PACKAGE_PROTECTED, () -> service().createPrice("free", price(1)));
        assertThat(service().getById("free", false).code()).isEqualTo("FREE");
        verifyNoInteractions(prices);
    }

    @Test
    void hidesPaidPackageWithoutActivePricesFromPublicCatalog() {
        when(packages.findById("pro")).thenReturn(Optional.of(
                ServicePackage.builder().code("PRO").active(true).build()));
        assertError(SERVICE_PACKAGE_NOT_FOUND, () -> service().getById("pro", false));
        assertThat(service().getById("pro", true).code()).isEqualTo("PRO");
    }

    @Test
    void validatesDurationAndRejectsDuplicatePrice() {
        when(packages.findById("pro")).thenReturn(Optional.of(ServicePackage.builder().code("PRO").build()));
        assertError(INVALID_PACKAGE_DURATION, () -> service().createPrice("pro", price(2)));
        when(prices.existsByPackageEntity_IdAndDurationMonths("pro", 3)).thenReturn(true);
        assertError(SERVICE_PACKAGE_PRICE_EXISTS, () -> service().createPrice("pro", price(3)));
    }

    @Test
    void creatingPriceLinksItToItsPackage() {
        var entity = ServicePackage.builder().id("pro").code("PRO").build();
        when(packages.findById("pro")).thenReturn(Optional.of(entity));
        when(prices.saveAndFlush(any(ServicePackagePrice.class))).thenAnswer(call -> {
            ServicePackagePrice saved = call.getArgument(0);
            assertThat(saved.getPackageEntity()).isSameAs(entity);
            return saved;
        });

        var response = service().createPrice("pro", price(6));

        assertThat(response.durationMonths()).isEqualTo(6);
        assertThat(response.price()).isEqualByComparingTo(BigDecimal.TEN);
    }

    @Test
    void cannotUpdateOrTogglePriceFromAnotherPackage() {
        when(packages.findById("pro")).thenReturn(Optional.of(ServicePackage.builder().code("PRO").build()));

        assertError(SERVICE_PACKAGE_PRICE_NOT_FOUND, () -> service().updatePrice("pro", "foreign", price(3)));
        assertError(SERVICE_PACKAGE_PRICE_NOT_FOUND, () -> service().setPriceActive("pro", "foreign", false));
        verify(prices, never()).saveAndFlush(any());
    }

    @Test
    void clampsBoostPaginationAndPreservesSort() {
        var request = PageRequest.of(0, 100, Sort.by("durationMonths", "code", "id"));
        when(boosts.findCatalog(false, request)).thenReturn(Page.empty(request));
        assertThat(boost().getAll(-2, 150, false).getPageSize()).isEqualTo(100);
    }

    @Test
    void normalizesBoostCodeAndName() {
        when(boosts.saveAndFlush(any(BoostServicePackage.class))).thenAnswer(call -> call.getArgument(0));
        var response = boost().create(new BoostServicePackageRequest(" featured ", " Featured ", 1, 0, 3,
                BigDecimal.TEN, true));
        assertThat(response.code()).isEqualTo("FEATURED");
        assertThat(response.name()).isEqualTo("Featured");
    }

    @Test
    void rejectsUnsupportedBoostDurationAndEmptySlots() {
        assertError(INVALID_PACKAGE_DURATION, () -> boost().create(
                new BoostServicePackageRequest("BOOST", "Boost", 1, 0, 12, BigDecimal.TEN, true)));
        assertError(INVALID_BOOST_PACKAGE, () -> boost().create(
                new BoostServicePackageRequest("BOOST", "Boost", 0, 0, 3, BigDecimal.TEN, true)));
        verify(boosts, never()).saveAndFlush(any());
    }

    @Test
    void inactiveBoostIsAvailableWithExplicitCatalogFlag() {
        when(boosts.findById("boost")).thenReturn(Optional.of(
                BoostServicePackage.builder().code("BOOST").active(false).build()));

        assertError(BOOST_PACKAGE_NOT_FOUND, () -> boost().getById("boost", false));
        assertThat(boost().getById("boost", true).code()).isEqualTo("BOOST");
    }

    @Test
    void serviceCatalogMapsResultsAndPreservesRequestedVisibility() {
        var page = PageRequest.of(0, 1, Sort.by("name", "id"));
        var servicePackage = ServicePackage.builder().id("pro").code("PRO").active(false).build();
        when(packages.findCatalog(true, page)).thenReturn(new org.springframework.data.domain.PageImpl<>(
                List.of(servicePackage), page, 1));

        var result = service().getAll(-1, 0, true);

        assertThat(result.getTotalElements()).isEqualTo(1);
        assertThat(result.getData()).singleElement().satisfies(item -> assertThat(item.id()).isEqualTo("pro"));
    }

    @Test
    void paidPackageCanBeRenamedThenDeactivated() {
        var entity = ServicePackage.builder().id("pro").code("PRO").active(true).build();
        when(packages.findById("pro")).thenReturn(Optional.of(entity));
        when(packages.saveAndFlush(entity)).thenReturn(entity);

        var updated = service().update("pro", new ServicePackageRequest(" plus ", " Plus ", 7, 2, 2, 0, true, true));
        var inactive = service().setActive("pro", false);

        assertThat(updated.code()).isEqualTo("PLUS");
        assertThat(updated.name()).isEqualTo("Plus");
        assertThat(inactive.active()).isFalse();
        assertError(SERVICE_PACKAGE_NOT_FOUND, () -> service().getPrices("pro", false));
        verifyNoInteractions(prices);
    }

    @Test
    void freePackageCannotBeRenamedToPaidPackage() {
        var entity = ServicePackage.builder().id("free").code("FREE").active(true).build();
        when(packages.findById("free")).thenReturn(Optional.of(entity));

        assertError(DEFAULT_SERVICE_PACKAGE_PROTECTED, () -> service().update("free",
                new ServicePackageRequest("PRO", "Pro", 3, 0, 0, 0, false, true)));
        assertThat(entity.getCode()).isEqualTo("FREE");
        verify(packages, never()).saveAndFlush(any());
    }

    @Test
    void updatesOwnedPriceAndIncludesItInCatalogWhenInactiveRequested() {
        var entity = ServicePackage.builder().id("pro").code("PRO").active(true).build();
        var price = ServicePackagePrice.builder().id("price").packageEntity(entity)
                .durationMonths(1).price(BigDecimal.ONE).active(true).build();
        when(packages.findById("pro")).thenReturn(Optional.of(entity));
        when(prices.findByIdAndPackageEntity_Id("price", "pro")).thenReturn(Optional.of(price));
        when(prices.saveAndFlush(price)).thenReturn(price);
        when(prices.findCatalog("pro", true)).thenReturn(List.of(price));

        var updated = service().updatePrice("pro", "price", price(3));
        service().setPriceActive("pro", "price", false);

        assertThat(updated.durationMonths()).isEqualTo(3);
        assertThat(updated.price()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(service().getPrices("pro", true)).singleElement()
                .satisfies(item -> assertThat(item.active()).isFalse());
    }

    @Test
    void editedBoostCanBeActivatedAndReadFromPublicCatalog() {
        var entity = BoostServicePackage.builder().id("boost").code("OLD").active(false).build();
        when(boosts.findById("boost")).thenReturn(Optional.of(entity));
        when(boosts.saveAndFlush(entity)).thenReturn(entity);

        boost().update("boost", new BoostServicePackageRequest(" new ", " New ", 2, 1, 6, BigDecimal.TEN, false));
        boost().setActive("boost", true);

        var publicEntry = boost().getById("boost", false);
        assertThat(publicEntry.code()).isEqualTo("NEW");
        assertThat(publicEntry.durationMonths()).isEqualTo(6);
        assertThat(publicEntry.active()).isTrue();
    }

    @Test
    void validFreePackageCanBeCreatedAndRenamedWithoutChangingRights() {
        var free = new ServicePackageRequest("FREE", "Free", 3, 0, 0, 0, false, true);
        when(packages.saveAndFlush(any(ServicePackage.class))).thenAnswer(call -> call.getArgument(0));

        assertThat(service().create(free).code()).isEqualTo("FREE");
        var entity = ServicePackage.builder().id("free").code("FREE").active(true).build();
        when(packages.findById("free")).thenReturn(Optional.of(entity));
        assertThat(service().update("free",
                new ServicePackageRequest("FREE", "New name", 3, 0, 0, 0, false, true)).name()).isEqualTo("New name");
    }

    @Test
    void servicePackageUpdateRejectsCodeAndDurationAlreadyUsedByAnotherRecord() {
        var entity = ServicePackage.builder().id("pro").code("PRO").build();
        var price = ServicePackagePrice.builder().id("price").packageEntity(entity).build();
        when(packages.findById("pro")).thenReturn(Optional.of(entity));
        when(packages.existsByCodeIgnoreCaseAndIdNot("OTHER", "pro")).thenReturn(true);
        when(prices.findByIdAndPackageEntity_Id("price", "pro")).thenReturn(Optional.of(price));
        when(prices.existsByPackageEntity_IdAndDurationMonthsAndIdNot("pro", 3, "price")).thenReturn(true);

        assertError(SERVICE_PACKAGE_CODE_EXISTS, () -> service().update("pro",
                new ServicePackageRequest("OTHER", "Other", 5, 1, 1, 0, false, true)));
        assertError(SERVICE_PACKAGE_PRICE_EXISTS, () -> service().updatePrice("pro", "price", price(3)));
        verify(packages, never()).saveAndFlush(any());
        verify(prices, never()).saveAndFlush(any());
    }

    @Test
    void boostCreationAndUpdateBothRejectDuplicateCodes() {
        var request = new BoostServicePackageRequest(" new ", "New", 1, 0, 3, BigDecimal.TEN, true);
        when(boosts.existsByCodeIgnoreCase("NEW")).thenReturn(true);
        when(boosts.findById("old")).thenReturn(Optional.of(BoostServicePackage.builder().id("old").build()));
        when(boosts.existsByCodeIgnoreCaseAndIdNot("NEW", "old")).thenReturn(true);

        assertError(BOOST_PACKAGE_CODE_EXISTS, () -> boost().create(request));
        assertError(BOOST_PACKAGE_CODE_EXISTS, () -> boost().update("old", request));
        verify(boosts, never()).saveAndFlush(any());
    }

    private ServicePackageServiceImpl service() {
        return new ServicePackageServiceImpl(packages, prices, Mappers.getMapper(ServicePackageMapper.class));
    }

    private BoostServicePackageServiceImpl boost() {
        return new BoostServicePackageServiceImpl(boosts, Mappers.getMapper(BoostServicePackageMapper.class));
    }

    private ServicePackagePriceRequest price(int months) {
        return new ServicePackagePriceRequest(months, BigDecimal.TEN, true);
    }
}
