package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.listing.repository.ListingRepository;
import com.tamdaptit.rentalmanagement.listing.entity.Listing;
import com.tamdaptit.rentalmanagement.listing.entity.enums.ListingStatus;
import com.tamdaptit.rentalmanagement.listing.service.ListingService;
import com.tamdaptit.rentalmanagement.payment.repository.PaymentRepository;
import com.tamdaptit.rentalmanagement.payment.entity.Payment;
import com.tamdaptit.rentalmanagement.payment.entity.enums.PaymentStatus;
import com.tamdaptit.rentalmanagement.payment.entity.enums.PaymentType;
import com.tamdaptit.rentalmanagement.subscription.dto.request.*;
import com.tamdaptit.rentalmanagement.subscription.entity.BoostServicePackageSubscription;
import com.tamdaptit.rentalmanagement.subscription.entity.BoostAllocation;
import com.tamdaptit.rentalmanagement.subscription.entity.BoostServicePackage;
import com.tamdaptit.rentalmanagement.subscription.entity.ServicePackage;
import com.tamdaptit.rentalmanagement.subscription.entity.ServicePackagePrice;
import com.tamdaptit.rentalmanagement.subscription.entity.ServicePackageSubscription;
import com.tamdaptit.rentalmanagement.subscription.entity.ServiceSubscriptionOrder;
import com.tamdaptit.rentalmanagement.subscription.entity.ServiceSubscriptionPeriod;
import com.tamdaptit.rentalmanagement.subscription.entity.enums.BoostSubscriptionStatus;
import com.tamdaptit.rentalmanagement.subscription.entity.enums.ServiceSubscriptionOrderStatus;
import com.tamdaptit.rentalmanagement.subscription.entity.enums.ServiceSubscriptionOrderType;
import com.tamdaptit.rentalmanagement.subscription.entity.enums.SubscriptionStatus;
import com.tamdaptit.rentalmanagement.subscription.mapper.ServiceSubscriptionMapper;
import com.tamdaptit.rentalmanagement.subscription.dto.response.ServiceSubscriptionPeriodResponse;
import com.tamdaptit.rentalmanagement.subscription.dto.response.SubscriptionRightsResponse;
import com.tamdaptit.rentalmanagement.subscription.mapper.BoostPurchaseMapper;
import com.tamdaptit.rentalmanagement.subscription.job.SubscriptionExpiryJob;
import com.tamdaptit.rentalmanagement.subscription.service.SubscriptionLifecycleService;
import com.tamdaptit.rentalmanagement.subscription.repository.*;
import com.tamdaptit.rentalmanagement.subscription.service.impl.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class SubscriptionWorkflowTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    @Mock UserRepository users;
    @Mock ListingService listingService;
    @Mock ListingRepository listings;
    @Mock BoostPurchaseRepository boosts;
    @Mock BoostAllocationRepository allocations;
    @Mock BoostServicePackageRepository packages;
    @Mock PaymentRepository payments;
    @Mock ServicePackagePriceRepository prices;
    @Mock ServicePackageSubscriptionRepository subscriptions;
    @Mock ServiceSubscriptionOrderRepository orders;
    @Mock ServiceSubscriptionPeriodRepository periods;
    @Mock ServiceSubscriptionMapper subscriptionMapper;
    @Mock BoostPurchaseMapper boostMapper;
    @Mock SubscriptionLifecycleService lifecycle;

    @Test
    void currentSubscriptionRequiresActiveOwner() {
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(User.builder().id("owner").status(UserStatus.INACTIVE).build()));
        var service = new ServiceSubscriptionServiceImpl(users, prices, subscriptions, orders, null, payments,
                listings, null, CLOCK);

        assertError(USER_INACTIVE, () -> service.getCurrent("owner"));
        verifyNoInteractions(prices, subscriptions, orders);
    }

    @Test
    void activeOwnerCannotPurchaseMissingBoostPackage() {
        activeOwner();

        assertError(BOOST_PACKAGE_NOT_FOUND, () -> purchase().create("owner", new BoostPurchaseRequest("missing")));
        verifyNoInteractions(boosts, payments);
    }

    @Test
    void boostCannotBeAppliedWithoutSuccessfulPayment() {
        activeOwner();
        when(boosts.findByIdAndLandlord_Id("boost", "owner")).thenReturn(Optional.of(
                BoostServicePackageSubscription.builder().id("boost").build()));

        assertError(SUBSCRIPTION_ORDER_NOT_PAID, () -> purchase().applyPaidBoost("owner", "boost"));
        verify(boosts, never()).save(any());
    }

    @Test
    void assigningBoostRejectsInvalidPriorityBeforeLookingUpListing() {
        activeOwner();
        var service = new BoostAllocationServiceImpl(users, listings, listingService, boosts, allocations, null, CLOCK);

        assertError(INVALID_REQUEST, () -> service.assign("owner", "listing", new BoostAllocationRequest("boost", 3)));
        verifyNoInteractions(listings);
    }

    @Test
    void activatesMatchingPaidBoostOnceAndRefreshesListingsOnce() {
        var now = LocalDateTime.now(CLOCK);
        var boost = paidBoost(now.plusMinutes(10), now.minusSeconds(1));

        assertThat(purchase().applyPaidBoost("owner", "boost")).isTrue();
        assertThat(purchase().applyPaidBoost("owner", "boost")).isTrue();

        assertThat(boost.getStatus()).isEqualTo(BoostSubscriptionStatus.ACTIVE);
        assertThat(boost.getStartAt()).isEqualTo(now);
        assertThat(boost.getEndAt()).isEqualTo(now.plusMonths(3));
        verify(boosts).saveAndFlush(boost);
        verify(listingService).refreshOwner("owner");
    }

    @Test
    void cancelsBoostWhenPaymentArrivesAtDeadline() {
        var deadline = LocalDateTime.now(CLOCK);
        var boost = paidBoost(deadline, deadline);

        assertThat(purchase().applyPaidBoost("owner", "boost")).isFalse();

        assertThat(boost.getStatus()).isEqualTo(BoostSubscriptionStatus.CANCELLED);
        assertThat(boost.getStartAt()).isNull();
        verify(boosts).saveAndFlush(boost);
        verifyNoInteractions(listingService);
    }

    @Test
    void firstTimeOwnerReceivesFreeListingRights() {
        activeOwner();

        var current = subscriptionService().getCurrent("owner");

        assertThat(current.free()).isTrue();
        assertThat(current.canSubmitListings()).isTrue();
        assertThat(current.rights().maxListings()).isEqualTo(3);
    }

    @Test
    void currentSubscriptionUsesCurrentPeriodRightsAndShowsNextPeriod() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var boundary = now.plusDays(1);
        var active = ServicePackageSubscription.builder().id("active").status(SubscriptionStatus.ACTIVE)
                .endAt(boundary.plusMonths(1)).build();
        var old = ServiceSubscriptionPeriod.builder().startAt(now.minusMonths(2)).endAt(now).build();
        var current = ServiceSubscriptionPeriod.builder().startAt(now).endAt(boundary).build();
        var next = ServiceSubscriptionPeriod.builder().startAt(boundary).endAt(boundary.plusMonths(1)).build();
        var rights = new SubscriptionRightsResponse("PRO", "Pro", 10, 2, 1, 0, true);
        var currentDto = new ServiceSubscriptionPeriodResponse("current", "active", "first", 2, now, boundary, rights);
        var nextDto = new ServiceSubscriptionPeriodResponse("next", "active", "renew", 3, boundary,
                boundary.plusMonths(1), rights);
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(active));
        when(periods.findBySubscription_IdOrderByPeriodNumberAsc("active")).thenReturn(List.of(old, current, next));
        when(subscriptionMapper.toResponse(current)).thenReturn(currentDto);
        when(subscriptionMapper.toResponse(next)).thenReturn(nextDto);
        when(subscriptionMapper.toRights(current)).thenReturn(rights);

        var result = subscriptionService().getCurrent("owner");

        assertThat(result.free()).isFalse();
        assertThat(result.canSubmitListings()).isTrue();
        assertThat(result.currentPeriod()).isEqualTo(currentDto);
        assertThat(result.nextPeriod()).isEqualTo(nextDto);
        assertThat(result.rights()).isEqualTo(rights);
        assertThat(result.subscriptionEndsAt()).isEqualTo(active.getEndAt());
    }

    @Test
    void synchronizationExpiresPendingOrderWithoutSuccessfulPayment() {
        activeOwner();
        var order = ServiceSubscriptionOrder.builder().id("unpaid").status(ServiceSubscriptionOrderStatus.PENDING_PAYMENT)
                .expiresAt(LocalDateTime.now(CLOCK)).build();
        when(orders.findByLandlord_IdAndStatusIn(eq("owner"), anyList())).thenReturn(List.of(order));

        subscriptionService().synchronizeOwner("owner");

        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.EXPIRED);
        verify(payments).findByServiceSubscriptionOrder_IdAndStatus("unpaid", PaymentStatus.SUCCESS);
        verify(orders).flush();
    }

    @Test
    void expiredSubscriptionDoesNotRestoreFreeRights() {
        activeOwner();
        var expired = ServicePackageSubscription.builder().status(SubscriptionStatus.EXPIRED).build();
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(expired));

        var result = subscriptionService().getCurrent("owner");

        assertThat(result.free()).isFalse();
        assertThat(result.canSubmitListings()).isFalse();
        assertThat(result.rights().maxListings()).isZero();
    }

    @Test
    void expiredPackageCannotBeRenewedByExtendingOldSubscription() {
        activeOwner();
        var expired = ServicePackageSubscription.builder().id("old-subscription")
                .status(SubscriptionStatus.ACTIVE).endAt(LocalDateTime.now(CLOCK)).build();
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(expired));
        var catalog = ServicePackage.builder().id("pro").code("PRO").name("Pro").active(true).build();
        var price = ServicePackagePrice.builder().packageEntity(catalog).price(BigDecimal.TEN)
                .durationMonths(3).active(true).build();
        when(prices.findById("price")).thenReturn(Optional.of(price));

        subscriptionService().createOrder("owner", new ServiceSubscriptionOrderRequest(
                "price", ServiceSubscriptionOrderType.RENEW));

        assertThat(expired.getStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
        verify(orders).saveAndFlush(argThat(order -> order.getType() == ServiceSubscriptionOrderType.PURCHASE
                && order.getSubscription() == null && "PRO".equals(order.getPackageCodeSnapshot())
                && order.getExpiresAt().equals(LocalDateTime.now(CLOCK).plusMinutes(15))));
    }

    @Test
    void scheduledChangeActivatesAtItsEffectiveTime() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var previous = ServicePackageSubscription.builder().status(SubscriptionStatus.ACTIVE).endAt(now).build();
        var next = ServicePackageSubscription.builder().endAt(now.plusMonths(1)).build();
        var change = ServiceSubscriptionOrder.builder().effectiveAt(now).subscription(next)
                .status(ServiceSubscriptionOrderStatus.SCHEDULED).build();
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(previous, next));
        when(orders.findByLandlord_IdAndStatusIn(eq("owner"), anyList())).thenReturn(List.of(change));

        subscriptionService().synchronizeOwner("owner");

        assertThat(previous.getStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(next.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(change.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.APPLIED);
        assertThat(change.getAppliedAt()).isEqualTo(now);
    }

    @Test
    void expiryJobDeduplicatesOwnersAndAttemptsEveryOwnerEvenAfterFailure() {
        var now = LocalDateTime.now(CLOCK);
        when(subscriptions.findLiveLandlordIds()).thenReturn(List.of("first"));
        when(listings.findLiveLandlordIds()).thenReturn(List.of("first", "second"));
        when(orders.findDueLandlordIds(now)).thenReturn(List.of("third"));
        doAnswer(call -> {
            if ("first".equals(call.getArgument(0))) {
                throw new IllegalStateException("temporary failure");
            }
            return null;
        }).when(lifecycle).refreshOwner(anyString());
        var job = new SubscriptionExpiryJob(subscriptions, orders, boosts, payments, listings, lifecycle, CLOCK);

        job.refreshDueOwners();

        verify(lifecycle).refreshOwner("first");
        verify(lifecycle).refreshOwner("second");
        verify(lifecycle).refreshOwner("third");
        verifyNoMoreInteractions(lifecycle);
    }

    @Test
    void lifecycleExpiresDuePaymentAndBoostsAndKeepsFuturePaymentPending() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var due = Payment.builder().status(PaymentStatus.PENDING).expiresAt(now).build();
        var future = Payment.builder().status(PaymentStatus.PENDING).expiresAt(now.plusSeconds(1)).build();
        var active = BoostServicePackageSubscription.builder().status(BoostSubscriptionStatus.ACTIVE)
                .endAt(now).build();
        var unpaid = BoostServicePackageSubscription.builder().status(BoostSubscriptionStatus.PENDING_PAYMENT)
                .paymentExpiresAt(now).build();
        when(payments.findByLandlord_IdAndStatus("owner", PaymentStatus.PENDING)).thenReturn(List.of(due, future));
        when(boosts.findByLandlord_IdAndStatus("owner", BoostSubscriptionStatus.ACTIVE)).thenReturn(List.of(active));
        when(boosts.findByLandlord_IdAndStatus("owner", BoostSubscriptionStatus.PENDING_PAYMENT))
                .thenReturn(List.of(unpaid));
        var service = new SubscriptionLifecycleService(users, payments, boosts, listingService, CLOCK);

        service.refreshOwner("owner");

        assertThat(due.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
        assertThat(future.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(active.getStatus()).isEqualTo(BoostSubscriptionStatus.EXPIRED);
        assertThat(unpaid.getStatus()).isEqualTo(BoostSubscriptionStatus.CANCELLED);
        var calls = inOrder(boosts, listingService);
        calls.verify(boosts).flush();
        calls.verify(listingService).refreshOwner("owner");
    }

    @Test
    void upgradeChargesOnlyPriceDifferenceForRemainingEntitlement() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var basic = ServicePackage.builder().id("basic").build();
        var current = ServicePackageSubscription.builder().id("current").packageEntity(basic)
                .status(SubscriptionStatus.ACTIVE).endAt(now.plusDays(5)).build();
        var old = ServiceSubscriptionPeriod.builder().startAt(now.minusDays(5)).endAt(now.plusDays(5))
                .billingMonths(BigDecimal.ONE).entitlementValue(BigDecimal.valueOf(100))
                .maxListingsSnapshot(3).defaultPriorityLevelSnapshot(0).lowPrioritySlotsSnapshot(0)
                .highPrioritySlotsSnapshot(0).hasStatsSnapshot(false).build();
        var pro = ServicePackage.builder().id("pro").code("PRO").name("Pro").active(true).maxListings(6)
                .defaultPriorityLevel(0).lowPrioritySlots(1).highPrioritySlots(1).hasStats(true).build();
        var price = ServicePackagePrice.builder().packageEntity(pro).durationMonths(1)
                .price(BigDecimal.valueOf(300)).active(true).build();
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(current));
        when(prices.findById("price")).thenReturn(Optional.of(price));
        when(periods.findBySubscription_IdOrderByPeriodNumberAsc("current")).thenReturn(List.of(old));

        subscriptionService().createOrder("owner", new ServiceSubscriptionOrderRequest(
                "price", ServiceSubscriptionOrderType.CHANGE));

        var captor = org.mockito.ArgumentCaptor.forClass(ServiceSubscriptionOrder.class);
        verify(orders).saveAndFlush(captor.capture());
        var order = captor.getValue();
        assertThat(order.getImmediateUpgrade()).isTrue();
        assertThat(order.getPreviousSubscription()).isSameAs(current);
        assertThat(order.getUpgradeMonths()).isEqualByComparingTo("0.5");
        assertThat(order.getUpgradeValue()).isEqualByComparingTo("150");
        assertThat(order.getPrice()).isEqualByComparingTo("100");
        assertThat(order.getPreviousEndAt()).isEqualTo(current.getEndAt());
    }

    @Test
    void paidRenewalAppendsPeriodAfterCurrentEnd() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var oldEnd = now.plusDays(5);
        var owner = User.builder().id("owner").build();
        var current = ServicePackageSubscription.builder().id("current").status(SubscriptionStatus.ACTIVE)
                .endAt(oldEnd).build();
        var order = ServiceSubscriptionOrder.builder().id("renew").landlord(owner)
                .type(ServiceSubscriptionOrderType.RENEW).status(ServiceSubscriptionOrderStatus.PENDING_PAYMENT)
                .price(BigDecimal.TEN).subscription(current).durationMonths(3).expiresAt(now.plusMinutes(10)).build();
        var payment = Payment.builder().type(PaymentType.SERVICE_PACKAGE).landlord(owner).paidAt(now)
                .expiresAt(now.plusMinutes(10)).amount(BigDecimal.TEN).build();
        when(orders.findByIdAndLandlord_Id("renew", "owner")).thenReturn(Optional.of(order));
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(current));
        when(payments.findByServiceSubscriptionOrder_IdAndStatus("renew", PaymentStatus.SUCCESS))
                .thenReturn(List.of(payment));
        when(periods.findBySubscription_IdOrderByPeriodNumberAsc("current")).thenReturn(List.of(
                ServiceSubscriptionPeriod.builder().periodNumber(1).build()));

        subscriptionService().applyPaidOrder("owner", "renew");

        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.APPLIED);
        assertThat(order.getPreviousEndAt()).isEqualTo(oldEnd);
        assertThat(order.getEffectiveAt()).isEqualTo(oldEnd);
        assertThat(current.getEndAt()).isEqualTo(oldEnd.plusMonths(3));
        verify(periods).saveAndFlush(argThat(period -> period.getSubscription() == current
                && period.getPeriodNumber() == 2 && oldEnd.equals(period.getStartAt())
                && oldEnd.plusMonths(3).equals(period.getEndAt())));
    }

    @Test
    void paidImmediateUpgradePreservesEndDateAndMovesConsumedListingQuota() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var end = now.plusDays(7);
        var owner = User.builder().id("owner").build();
        var active = ServicePackageSubscription.builder().id("old").endAt(end)
                .status(SubscriptionStatus.ACTIVE).build();
        var oldPeriod = ServiceSubscriptionPeriod.builder().id("old-period").startAt(now.minusDays(1))
                .endAt(end).build();
        var newPeriod = ServiceSubscriptionPeriod.builder().id("new-period").build();
        var listing = Listing.builder().id("listing").postingQuotaPeriod(oldPeriod).priorityQuotaPeriod(oldPeriod)
                .serviceSubscriptionPeriod(oldPeriod).packagePriorityLevel(1).build();
        var order = ServiceSubscriptionOrder.builder().id("upgrade").landlord(owner)
                .type(ServiceSubscriptionOrderType.CHANGE).status(ServiceSubscriptionOrderStatus.PENDING_PAYMENT)
                .previousSubscription(active).previousEndAt(end).immediateUpgrade(true).durationMonths(1)
                .defaultPriorityLevelSnapshot(1).price(BigDecimal.TEN).expiresAt(now.plusMinutes(5)).build();
        var payment = Payment.builder().landlord(owner).type(PaymentType.SERVICE_PACKAGE)
                .amount(BigDecimal.TEN).paidAt(now).expiresAt(now.plusMinutes(5)).build();
        when(orders.findByIdAndLandlord_Id("upgrade", "owner")).thenReturn(Optional.of(order));
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(active));
        when(payments.findByServiceSubscriptionOrder_IdAndStatus("upgrade", PaymentStatus.SUCCESS))
                .thenReturn(List.of(payment));
        when(periods.findBySubscription_IdOrderByPeriodNumberAsc("old")).thenReturn(List.of(oldPeriod));
        when(periods.findBySubscription_IdOrderByPeriodNumberAsc("new")).thenReturn(List.of(newPeriod));
        when(listings.findByProperty_Landlord_Id("owner")).thenReturn(List.of(listing));
        when(subscriptions.saveAndFlush(any(ServicePackageSubscription.class))).thenAnswer(call -> {
            ServicePackageSubscription saved = call.getArgument(0);
            if (saved != active) {
                saved.setId("new");
            }
            return saved;
        });

        subscriptionService().applyPaidOrder("owner", "upgrade");

        assertThat(active.getStatus()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.APPLIED);
        assertThat(order.getEndAt()).isEqualTo(end);
        assertThat(listing.getPostingQuotaPeriod()).isSameAs(newPeriod);
        assertThat(listing.getPriorityQuotaPeriod()).isSameAs(newPeriod);
        assertThat(listing.getPackagePriorityLevel()).isZero();
        assertThat(listing.getServiceSubscriptionPeriod()).isNull();
        verify(listings).flush();
    }

    @Test
    void orderPaidAtDeadlineRequiresManualReviewAndCreatesNoPeriod() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var owner = User.builder().id("owner").build();
        var order = ServiceSubscriptionOrder.builder().id("late").landlord(owner)
                .type(ServiceSubscriptionOrderType.PURCHASE).status(ServiceSubscriptionOrderStatus.PENDING_PAYMENT)
                .price(BigDecimal.TEN).expiresAt(now).build();
        var payment = Payment.builder().landlord(owner).type(PaymentType.SERVICE_PACKAGE)
                .amount(BigDecimal.TEN).paidAt(now).expiresAt(now.plusMinutes(1)).build();
        when(orders.findByIdAndLandlord_Id("late", "owner")).thenReturn(Optional.of(order));
        when(payments.findByServiceSubscriptionOrder_IdAndStatus("late", PaymentStatus.SUCCESS))
                .thenReturn(List.of(payment));

        subscriptionService().applyPaidOrder("owner", "late");

        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.REQUIRES_REVIEW);
        verify(orders).saveAndFlush(order);
        verifyNoInteractions(periods, listings);
    }

    @Test
    void confirmingPaidChangeSchedulesNewPackageAndIsIdempotent() {
        var order = orderAwaitingConfirmation(5);

        subscriptionService().confirmChange("admin", "change");
        subscriptionService().confirmChange("admin", "change");

        var oldEnd = order.getPreviousSubscription().getEndAt();
        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.SCHEDULED);
        assertThat(order.getEffectiveAt()).isEqualTo(oldEnd);
        assertThat(order.getConfirmedBy().getId()).isEqualTo("admin");
        assertThat(order.getConfirmedAt()).isEqualTo(LocalDateTime.now(CLOCK));
        assertThat(order.getSubscription().getStatus()).isEqualTo(SubscriptionStatus.SCHEDULED);
        verify(periods).saveAndFlush(argThat(period -> period.getOrder() == order
                && period.getStartAt().equals(oldEnd) && period.getEndAt().equals(oldEnd.plusMonths(1))));
    }

    @Test
    void confirmingPaidChangeStartsTodayIfPriorPackageAlreadyEnded() {
        var order = orderAwaitingConfirmation(-1);

        subscriptionService().confirmChange("admin", "change");

        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.APPLIED);
        assertThat(order.getEffectiveAt()).isEqualTo(LocalDateTime.now(CLOCK));
        assertThat(order.getSubscription().getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(order.getPreviousSubscription().getStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    @Test
    void confirmingChangeWithoutPaymentCannotCreatePeriod() {
        var order = orderAwaitingConfirmation(5);
        when(payments.findByServiceSubscriptionOrder_IdAndStatus("change", PaymentStatus.SUCCESS)).thenReturn(List.of());

        assertError(SUBSCRIPTION_ORDER_NOT_PAID, () -> subscriptionService().confirmChange("admin", "change"));

        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.AWAITING_ADMIN_CONFIRMATION);
        verifyNoInteractions(periods);
    }

    @Test
    void assigningBoostUsesSlotAndUnassigningReleasesActivePriority() {
        var boost = boostAllocationTarget();
        var saved = org.mockito.ArgumentCaptor.forClass(BoostAllocation.class);
        var service = new BoostAllocationServiceImpl(users, listings, listingService, boosts, allocations, null, CLOCK);

        var result = service.assign("owner", "listing", new BoostAllocationRequest("boost", 2));

        verify(allocations).saveAndFlush(saved.capture());
        var allocation = saved.getValue();
        assertThat(allocation.getSubscription()).isSameAs(boost);
        assertThat(allocation.getActive()).isTrue();
        assertThat(result.listingId()).isEqualTo("listing");
        assertThat(result.level()).isEqualTo(2);
        when(allocations.findByListing_IdAndActiveTrue("listing")).thenReturn(Optional.of(allocation));

        service.unassign("owner", "listing");

        assertThat(allocation.getActive()).isFalse();
        verify(listingService, times(2)).refreshOwner("owner");
    }

    @Test
    void consumedBoostSlotCannotBeAssignedToAdditionalListingEvenWhenInactive() {
        boostAllocationTarget();
        var oldAllocation = new BoostAllocation();
        oldAllocation.setPriorityLevel(2);
        oldAllocation.setActive(false);
        when(allocations.findBySubscription_Id("boost")).thenReturn(List.of(oldAllocation));
        var service = new BoostAllocationServiceImpl(users, listings, listingService, boosts, allocations, null, CLOCK);

        assertError(BOOST_SLOTS_EXCEEDED, () -> service.assign("owner", "listing",
                new BoostAllocationRequest("boost", 2)));
        verify(allocations, never()).saveAndFlush(any());
        verifyNoInteractions(listingService);
    }

    @Test
    void previouslyConsumedSlotCanBeReactivatedForSameListing() {
        var boost = boostAllocationTarget();
        var allocation = new BoostAllocation();
        allocation.setActive(false);
        when(allocations.findByListing_IdAndSubscription_IdAndPriorityLevel("listing", "boost", 2))
                .thenReturn(Optional.of(allocation));
        var service = new BoostAllocationServiceImpl(users, listings, listingService, boosts, allocations, boostMapper, CLOCK);

        service.assign("owner", "listing", new BoostAllocationRequest("boost", 2));

        assertThat(allocation.getActive()).isTrue();
        assertThat(allocation.getSubscription()).isSameAs(boost);
        verify(allocations).saveAndFlush(allocation);
        verify(allocations, never()).findBySubscription_Id("boost");
    }

    @Test
    void activeBoostCountsConsumedSlotsButReturnsOnlyActiveAllocations() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var boost = BoostServicePackageSubscription.builder().id("boost").status(BoostSubscriptionStatus.ACTIVE)
                .startAt(now.minusDays(1)).endAt(now.plusDays(1))
                .highPrioritySlotsSnapshot(2).lowPrioritySlotsSnapshot(1).build();
        var activeAllocation = BoostAllocation.builder().listing(Listing.builder().id("listing").build())
                .priorityLevel(2).subscription(boost).active(true).build();
        var inactiveAllocation = BoostAllocation.builder().priorityLevel(1).active(false).build();
        when(boosts.findByLandlord_IdAndStatus("owner", BoostSubscriptionStatus.ACTIVE)).thenReturn(List.of(boost));
        when(allocations.findBySubscription_Id("boost")).thenReturn(List.of(activeAllocation, inactiveAllocation));
        var service = new BoostAllocationServiceImpl(users, listings, listingService, boosts, allocations, boostMapper, CLOCK);

        var result = service.getActive("owner").getFirst();

        assertThat(result.usedHighPrioritySlots()).isEqualTo(1);
        assertThat(result.usedLowPrioritySlots()).isEqualTo(1);
        assertThat(result.remainingHighPrioritySlots()).isEqualTo(1);
        assertThat(result.remainingLowPrioritySlots()).isZero();
        assertThat(result.allocations()).extracting(allocation -> allocation.listingId()).containsExactly("listing");
    }

    private BoostServicePackageSubscription boostAllocationTarget() {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var listing = Listing.builder().id("listing").status(ListingStatus.PUBLISHED)
                .expiresAt(now.plusDays(1)).build();
        var boost = BoostServicePackageSubscription.builder().id("boost").status(BoostSubscriptionStatus.ACTIVE)
                .startAt(now.minusDays(1)).endAt(now.plusDays(1)).highPrioritySlotsSnapshot(1).build();
        when(listings.findByIdAndProperty_Landlord_Id("listing", "owner")).thenReturn(Optional.of(listing));
        when(boosts.findByIdAndLandlord_Id("boost", "owner")).thenReturn(Optional.of(boost));
        return boost;
    }

    private ServiceSubscriptionOrder orderAwaitingConfirmation(int remainingDays) {
        activeOwner();
        var now = LocalDateTime.now(CLOCK);
        var owner = User.builder().id("owner").build();
        var previous = ServicePackageSubscription.builder().id("previous").status(SubscriptionStatus.ACTIVE)
                .endAt(now.plusDays(remainingDays)).build();
        var order = ServiceSubscriptionOrder.builder().id("change").landlord(owner).previousSubscription(previous)
                .type(ServiceSubscriptionOrderType.CHANGE).status(ServiceSubscriptionOrderStatus.AWAITING_ADMIN_CONFIRMATION)
                .durationMonths(1).price(BigDecimal.TEN).build();
        var payment = Payment.builder().type(PaymentType.SERVICE_PACKAGE).landlord(owner)
                .amount(BigDecimal.TEN).paidAt(now.minusMinutes(1)).build();
        when(users.findById("admin")).thenReturn(Optional.of(User.builder().id("admin").build()));
        when(orders.findLandlordIdById("change")).thenReturn(Optional.of("owner"));
        when(orders.findByIdAndLandlord_Id("change", "owner")).thenReturn(Optional.of(order));
        when(subscriptions.findByLandlord_IdOrderByStartAtAsc("owner")).thenReturn(List.of(previous));
        when(payments.findByServiceSubscriptionOrder_IdAndStatus("change", PaymentStatus.SUCCESS))
                .thenReturn(List.of(payment));
        lenient().when(subscriptions.saveAndFlush(any(ServicePackageSubscription.class)))
                .thenAnswer(call -> call.getArgument(0));
        return order;
    }

    private ServiceSubscriptionServiceImpl subscriptionService() {
        return new ServiceSubscriptionServiceImpl(users, prices, subscriptions, orders, periods, payments,
                listings, subscriptionMapper, CLOCK);
    }

    private BoostServicePackageSubscription paidBoost(LocalDateTime deadline, LocalDateTime paidAt) {
        activeOwner();
        var boost = BoostServicePackageSubscription.builder().id("boost").price(BigDecimal.TEN)
                .durationMonthsSnapshot(3).paymentExpiresAt(deadline).build();
        var payment = Payment.builder().landlord(User.builder().id("owner").build())
                .amount(BigDecimal.TEN).paidAt(paidAt).expiresAt(paidAt.plusMinutes(15)).build();
        when(boosts.findByIdAndLandlord_Id("boost", "owner")).thenReturn(Optional.of(boost));
        when(payments.findByBoostSubscription_IdAndStatus("boost", PaymentStatus.SUCCESS))
                .thenReturn(List.of(payment));
        return boost;
    }

    private BoostPurchaseServiceImpl purchase() {
        return new BoostPurchaseServiceImpl(users, listingService, boosts, packages, payments, boostMapper, CLOCK);
    }

    @Test
    void boostPurchaseSnapshotsCatalogTermsAndSetsPaymentDeadline() {
        activeOwner();
        var catalog = BoostServicePackage.builder().id("catalog").name("Boost").price(BigDecimal.TEN)
                .highPrioritySlots(2).lowPrioritySlots(1).durationMonths(3).active(true).build();
        when(packages.findById("catalog")).thenReturn(Optional.of(catalog));
        when(boosts.saveAndFlush(any(BoostServicePackageSubscription.class))).thenAnswer(call -> call.getArgument(0));
        var captor = org.mockito.ArgumentCaptor.forClass(BoostServicePackageSubscription.class);

        purchase().create("owner", new BoostPurchaseRequest("catalog"));

        verify(boosts).saveAndFlush(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getLandlord().getId()).isEqualTo("owner");
        assertThat(saved.getPrice()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(saved.getStatus()).isEqualTo(BoostSubscriptionStatus.PENDING_PAYMENT);
        assertThat(saved.getPackageNameSnapshot()).isEqualTo("Boost");
        assertThat(saved.getHighPrioritySlotsSnapshot()).isEqualTo(2);
        assertThat(saved.getLowPrioritySlotsSnapshot()).isEqualTo(1);
        assertThat(saved.getDurationMonthsSnapshot()).isEqualTo(3);
        assertThat(saved.getPaymentExpiresAt()).isEqualTo(LocalDateTime.now(CLOCK).plusMinutes(15));
    }

    @Test
    void inactiveOwnerAndInvalidBoostCatalogCannotCreatePurchase() {
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(
                User.builder().id("owner").status(UserStatus.INACTIVE).build()));
        var request = new BoostPurchaseRequest("catalog");
        assertError(USER_INACTIVE, () -> purchase().create("owner", request));

        activeOwner();
        var invalid = BoostServicePackage.builder().active(true).durationMonths(12).build();
        when(packages.findById("catalog")).thenReturn(Optional.of(invalid));
        assertError(BOOST_PACKAGE_NOT_FOUND, () -> purchase().create("owner", request));
        verify(boosts, never()).saveAndFlush(any());
    }

    @Test
    void retryingAlreadyAppliedExpiredBoostDoesNotReactivateIt() {
        var now = LocalDateTime.now(CLOCK);
        var boost = paidBoost(now.plusMinutes(10), now.minusMinutes(1));
        boost.setStatus(BoostSubscriptionStatus.EXPIRED);
        boost.setStartAt(now.minusMonths(4));

        assertThat(purchase().applyPaidBoost("owner", "boost")).isTrue();
        assertThat(boost.getStatus()).isEqualTo(BoostSubscriptionStatus.EXPIRED);
        verify(boosts, never()).saveAndFlush(any());
        verifyNoInteractions(listingService);
    }

    @Test
    void subscriptionListsUseSeparateOwnerAndStatusQueriesAndStableSort() {
        activeOwner();
        when(users.findById("owner")).thenReturn(Optional.of(User.builder().id("owner").build()));
        var startPage = PageRequest.of(0, 100, Sort.by(Sort.Direction.DESC, "startAt", "id"));
        var orderPage = PageRequest.of(0, 100, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(subscriptions.findByLandlord_Id("owner", startPage)).thenReturn(Page.empty(startPage));
        when(orders.findByLandlord_Id("owner", orderPage)).thenReturn(Page.empty(orderPage));
        when(periods.findBySubscription_Landlord_Id("owner", startPage)).thenReturn(Page.empty(startPage));
        when(orders.findByStatus(ServiceSubscriptionOrderStatus.AWAITING_ADMIN_CONFIRMATION, orderPage))
                .thenReturn(Page.empty(orderPage));
        when(boosts.findByLandlord_Id("owner", orderPage)).thenReturn(Page.empty(orderPage));

        var service = subscriptionService();
        assertThat(service.getHistory("owner", -1, 101).getPageSize()).isEqualTo(100);
        assertThat(service.getOrders("owner", -1, 101).getData()).isEmpty();
        assertThat(service.getPeriods("owner", -1, 101).getCurrentPage()).isZero();
        assertThat(service.getAwaitingConfirmation(-1, 101).getData()).isEmpty();
        assertThat(purchase().getHistory("owner", -1, 101).getPageSize()).isEqualTo(100);
        assertError(SUBSCRIPTION_ORDER_NOT_FOUND, () -> service.getOrder("owner", "unknown"));
    }

    private void activeOwner() {
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(
                User.builder().id("owner").status(UserStatus.ACTIVE).build()));
    }
}
