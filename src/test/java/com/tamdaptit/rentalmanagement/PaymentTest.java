package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.payment.config.VnPayConfig;
import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.payment.entity.Payment;
import com.tamdaptit.rentalmanagement.payment.entity.Invoice;
import com.tamdaptit.rentalmanagement.payment.dto.response.InvoiceResponse;
import com.tamdaptit.rentalmanagement.payment.entity.enums.PaymentStatus;
import com.tamdaptit.rentalmanagement.payment.entity.enums.PaymentType;
import com.tamdaptit.rentalmanagement.payment.entity.enums.PaymentMethod;
import com.tamdaptit.rentalmanagement.payment.repository.InvoiceRepository;
import com.tamdaptit.rentalmanagement.payment.repository.PaymentRepository;
import com.tamdaptit.rentalmanagement.payment.service.VnPaySigner;
import com.tamdaptit.rentalmanagement.payment.service.impl.PaymentServiceImpl;
import com.tamdaptit.rentalmanagement.payment.service.impl.PaymentQueryServiceImpl;
import com.tamdaptit.rentalmanagement.payment.service.PaymentService;
import com.tamdaptit.rentalmanagement.payment.service.VnPayQueryClient;
import com.tamdaptit.rentalmanagement.payment.dto.response.PaymentQuerySnapshot;
import com.tamdaptit.rentalmanagement.payment.dto.response.PaymentResponse;
import com.tamdaptit.rentalmanagement.payment.dto.request.PaymentRequest;
import com.tamdaptit.rentalmanagement.payment.mapper.PaymentMapper;
import com.tamdaptit.rentalmanagement.subscription.entity.BoostServicePackageSubscription;
import com.tamdaptit.rentalmanagement.subscription.entity.enums.BoostSubscriptionStatus;
import com.tamdaptit.rentalmanagement.subscription.repository.BoostPurchaseRepository;
import com.tamdaptit.rentalmanagement.subscription.entity.ServiceSubscriptionOrder;
import com.tamdaptit.rentalmanagement.subscription.entity.enums.ServiceSubscriptionOrderStatus;
import com.tamdaptit.rentalmanagement.subscription.entity.enums.ServiceSubscriptionOrderType;
import com.tamdaptit.rentalmanagement.subscription.dto.response.CurrentSubscriptionResponse;
import com.tamdaptit.rentalmanagement.subscription.repository.ServiceSubscriptionOrderRepository;
import com.tamdaptit.rentalmanagement.subscription.service.ServiceSubscriptionService;
import com.tamdaptit.rentalmanagement.subscription.service.BoostPurchaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.Map;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;

class PaymentTest {
    private final VnPayConfig config = new VnPayConfig("TEST", "unit-test-secret", "https://example.test/pay",
            "https://example.test/return", "", "");
    private final VnPaySigner signer = new VnPaySigner(config);
    private final PaymentRepository payments = Mockito.mock(PaymentRepository.class);
    private final UserRepository users = Mockito.mock(UserRepository.class);
    private final InvoiceRepository invoices = Mockito.mock(InvoiceRepository.class);
    private final BoostPurchaseService boosts = Mockito.mock(BoostPurchaseService.class);
    private final BoostPurchaseRepository boostRepository = Mockito.mock(BoostPurchaseRepository.class);
    private final ServiceSubscriptionOrderRepository orders = Mockito.mock(ServiceSubscriptionOrderRepository.class);
    private final ServiceSubscriptionService subscriptions = Mockito.mock(ServiceSubscriptionService.class);
    private final PaymentMapper mapper = Mockito.mock(PaymentMapper.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    private final PaymentServiceImpl service = new PaymentServiceImpl(payments, invoices, users, orders, boostRepository,
            subscriptions, boosts, config, signer, mapper, clock);

    @Test
    void createsCheckoutWithSignedAmountAndExpiresStalePayment() {
        var now = LocalDateTime.now(clock);
        var boost = checkoutBoost(now.plusMinutes(5), BigDecimal.valueOf(150));
        var expired = Payment.builder().status(PaymentStatus.PENDING).expiresAt(now).build();
        when(payments.findByLandlord_IdAndStatus("owner", PaymentStatus.PENDING)).thenReturn(List.of(expired));

        var result = service.checkout("owner", new PaymentRequest(PaymentType.BOOST_PACKAGE, "boost"), "127.0.0.1");

        var saved = org.mockito.ArgumentCaptor.forClass(Payment.class);
        verify(payments).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getBoostSubscription()).isSameAs(boost);
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(now.plusMinutes(5));
        assertThat(expired.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
        var uri = java.net.URI.create(result.paymentUrl());
        var parameters = new LinkedMultiValueMap<String, String>();
        for (String entry : uri.getRawQuery().split("&")) {
            String[] parts = entry.split("=", 2);
            parameters.add(parts[0], java.net.URLDecoder.decode(parts[1], java.nio.charset.StandardCharsets.UTF_8));
        }
        assertThat(uri.getHost()).isEqualTo("example.test");
        assertThat(parameters.getFirst("vnp_Amount")).isEqualTo("15000");
        assertThat(parameters.getFirst("vnp_TxnRef")).isEqualTo(saved.getValue().getMerchantOrderId());
        assertThat(signer.verify(parameters)).isTrue();
    }

    @Test
    void reusesPendingCheckoutForSameBoost() {
        var now = LocalDateTime.now(clock);
        var boost = checkoutBoost(now.plusMinutes(5), BigDecimal.TEN);
        var pending = Payment.builder().id("existing").merchantOrderId("existing-reference")
                .type(PaymentType.BOOST_PACKAGE).boostSubscription(boost).amount(BigDecimal.TEN)
                .vnPayCreateDate(now).expiresAt(now.plusMinutes(5)).build();
        when(payments.findByLandlord_IdAndStatus("owner", PaymentStatus.PENDING)).thenReturn(List.of(pending));

        var result = service.checkout("owner", new PaymentRequest(PaymentType.BOOST_PACKAGE, "boost"), "127.0.0.1");

        assertThat(result.paymentUrl()).contains("vnp_TxnRef=existing-reference");
        verify(payments, never()).saveAndFlush(any());
    }

    @Test
    void checkoutRejectsExpiredBoostAndFractionalVnd() {
        var now = LocalDateTime.now(clock);
        var request = new PaymentRequest(PaymentType.BOOST_PACKAGE, "boost");
        checkoutBoost(now, BigDecimal.TEN);
        assertError(PAYMENT_CHECKOUT_UNAVAILABLE, () -> service.checkout("owner", request, "127.0.0.1"));
        checkoutBoost(now.plusSeconds(1), new BigDecimal("10.01"));
        assertError(PAYMENT_AMOUNT_INVALID, () -> service.checkout("owner", request, "127.0.0.1"));
        verify(payments, never()).saveAndFlush(any());
    }

    @Test
    void firstPackageCheckoutUsesOrderAmountAndDeadline() {
        var order = checkoutOrder();
        when(subscriptions.getCurrent("owner")).thenReturn(
                new CurrentSubscriptionResponse(null, true, true, null, null, null, null, null));

        var result = service.checkout("owner",
                new PaymentRequest(PaymentType.SERVICE_PACKAGE, "order"), "127.0.0.1");

        assertThat(result.paymentUrl()).contains("vnp_Amount=25000");
        verify(subscriptions).getOrder("owner", "order");
        verify(payments).saveAndFlush(argThat(payment -> payment.getServiceSubscriptionOrder() == order
                && order.getExpiresAt().equals(payment.getExpiresAt())
                && order.getPrice().equals(payment.getAmount())));
    }

    @Test
    void packagePurchaseCheckoutRejectsOwnerWithExistingActiveSubscription() {
        var order = checkoutOrder();
        when(subscriptions.getCurrent("owner")).thenReturn(
                new CurrentSubscriptionResponse("active", false, true, order.getExpiresAt(), null, null, null, null));

        assertError(PAYMENT_CHECKOUT_UNAVAILABLE, () -> service.checkout("owner",
                new PaymentRequest(PaymentType.SERVICE_PACKAGE, "order"), "127.0.0.1"));
        verify(payments, never()).saveAndFlush(any());
    }

    private ServiceSubscriptionOrder checkoutOrder() {
        var order = ServiceSubscriptionOrder.builder().id("order").status(ServiceSubscriptionOrderStatus.PENDING_PAYMENT)
                .type(ServiceSubscriptionOrderType.PURCHASE).price(BigDecimal.valueOf(250))
                .expiresAt(LocalDateTime.now(clock).plusMinutes(8)).build();
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(User.builder().id("owner").build()));
        when(orders.findByIdAndLandlord_Id("order", "owner")).thenReturn(Optional.of(order));
        return order;
    }

    private BoostServicePackageSubscription checkoutBoost(LocalDateTime deadline, BigDecimal price) {
        var boost = BoostServicePackageSubscription.builder().id("boost").status(BoostSubscriptionStatus.PENDING_PAYMENT)
                .price(price).paymentExpiresAt(deadline).build();
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(User.builder().id("owner").build()));
        when(boostRepository.findByIdAndLandlord_Id("boost", "owner")).thenReturn(Optional.of(boost));
        return boost;
    }

    @Test
    void canonicalizesOnlyNonemptyPaymentFieldsInSortedOrder() {
        assertThat(signer.canonical(Map.of("vnp_Z", "A B+C", "vnp_A", "10",
                "vnp_SecureHash", "hash", "vnp_SecureHashType", "ignored", "vnp_Empty", "", "other", "ignored")))
                .isEqualTo("vnp_A=10&vnp_Z=A+B%2BC");
    }

    @Test
    void validatesSignatureAndRejectsChangedOrDuplicatedAmounts() {
        var parameters = new LinkedMultiValueMap<String, String>();
        parameters.add("vnp_Amount", "10000");
        parameters.add("vnp_SecureHash", signer.sign(parameters.toSingleValueMap()));
        assertThat(signer.verify(parameters)).isTrue();

        parameters.set("vnp_Amount", "20000");
        assertThat(signer.verify(parameters)).isFalse();

        parameters.set("vnp_Amount", "10000");
        parameters.add("vnp_Amount", "10000");
        assertThat(signer.verify(parameters)).isFalse();
    }

    @Test
    void rejectsUnsignedIpnBeforeReadingPayment() {
        assertThat(service.processIpn(new LinkedMultiValueMap<>()).code()).isEqualTo("97");
        verifyNoInteractions(payments);
    }

    @Test
    void rejectsSignedIpnFromDifferentTerminal() {
        var parameters = new LinkedMultiValueMap<String, String>();
        parameters.add("vnp_TmnCode", "OTHER");
        parameters.add("vnp_SecureHash", signer.sign(parameters.toSingleValueMap()));

        assertThat(service.processIpn(parameters).code()).isEqualTo("97");
        verifyNoInteractions(payments);
    }

    @Test
    void regularUserLookupIsScopedToOwner() {
        assertError(PAYMENT_NOT_FOUND, () -> service.getById("owner", "payment", false));
        verify(payments).findByIdAndLandlord_Id("payment", "owner");
    }

    @Test
    void adminLookupUsesPaymentId() {
        assertError(PAYMENT_NOT_FOUND, () -> service.getById("admin", "payment", true));
        verify(payments).findById("payment");
    }

    @Test
    void validCallbackForUnknownReferenceDoesNotLockAnOwner() {
        assertThat(service.processIpn(signedCallback("10000")).code()).isEqualTo("01");
        verifyNoInteractions(users);
    }

    @Test
    void rejectsWrongAmountAndAcknowledgesAnAlreadyConfirmedPayment() {
        when(payments.findLandlordIdByReference("reference")).thenReturn(Optional.of("owner"));
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(User.builder().id("owner").build()));
        when(payments.findByMerchantOrderId("reference")).thenReturn(Optional.of(
                Payment.builder().amount(BigDecimal.valueOf(100)).status(PaymentStatus.SUCCESS).build()));

        assertThat(service.processIpn(signedCallback("10001")).code()).isEqualTo("04");
        assertThat(service.processIpn(signedCallback("10000")).code()).isEqualTo("02");
    }

    @Test
    void successfulBoostCallbackCreatesOneInvoiceAndAppliesBoostOnce() {
        var owner = User.builder().id("owner").fullName("Test Owner").build();
        var boost = BoostServicePackageSubscription.builder().id("boost").build();
        var payment = Payment.builder().merchantOrderId("reference").landlord(owner).boostSubscription(boost)
                .type(PaymentType.BOOST_PACKAGE).status(PaymentStatus.PENDING).amount(BigDecimal.valueOf(100))
                .expiresAt(LocalDateTime.now(clock).plusMinutes(15)).build();
        when(payments.findLandlordIdByReference("reference")).thenReturn(Optional.of("owner"));
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(owner));
        when(payments.findByMerchantOrderId("reference")).thenReturn(Optional.of(payment));
        when(boosts.applyPaidBoost("owner", "boost")).thenReturn(true);
        var callback = signedCallback("10000");
        callback.set("vnp_ResponseCode", "00");
        callback.set("vnp_TransactionStatus", "00");
        callback.set("vnp_TransactionNo", "12345");
        callback.set("vnp_PayDate", "20260101000000");
        callback.set("vnp_SecureHash", signer.sign(callback.toSingleValueMap()));

        assertThat(service.processIpn(callback).code()).isEqualTo("00");
        assertThat(service.processIpn(callback).code()).isEqualTo("02");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(payment.getProviderTxnId()).isEqualTo("12345");
        verify(payments).saveAndFlush(payment);
        verify(boosts).applyPaidBoost("owner", "boost");
        verify(invoices).saveAndFlush(argThat(invoice -> invoice.getPayment() == payment
                && "INV-reference".equals(invoice.getInvoiceNo())
                && invoice.getTotalAmount().compareTo(BigDecimal.valueOf(100)) == 0));
    }

    @Test
    void callbackAtExpirationRecordsCollectionButLeavesOrderForManualReview() {
        var now = LocalDateTime.now(clock);
        var owner = User.builder().id("owner").build();
        var order = ServiceSubscriptionOrder.builder().id("order")
                .status(ServiceSubscriptionOrderStatus.PENDING_PAYMENT).build();
        var payment = Payment.builder().merchantOrderId("reference").landlord(owner).serviceSubscriptionOrder(order)
                .type(PaymentType.SERVICE_PACKAGE).status(PaymentStatus.PENDING).amount(BigDecimal.valueOf(100))
                .expiresAt(now).build();
        when(payments.findLandlordIdByReference("reference")).thenReturn(Optional.of("owner"));
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(owner));
        when(payments.findByMerchantOrderId("reference")).thenReturn(Optional.of(payment));
        when(orders.findByIdAndLandlord_Id("order", "owner")).thenReturn(Optional.of(order));
        var callback = signedCallback("10000");
        callback.set("vnp_ResponseCode", "00");
        callback.set("vnp_TransactionStatus", "00");
        callback.set("vnp_TransactionNo", "12345");
        callback.set("vnp_PayDate", "20260101000000");
        callback.set("vnp_SecureHash", signer.sign(callback.toSingleValueMap()));

        assertThat(service.processIpn(callback).code()).isEqualTo("00");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(payment.getRequiresReview()).isTrue();
        assertThat(payment.getReviewReason()).isEqualTo("PAID_AFTER_DEADLINE");
        assertThat(order.getStatus()).isEqualTo(ServiceSubscriptionOrderStatus.REQUIRES_REVIEW);
        verifyNoInteractions(subscriptions, boosts);
        verify(invoices).saveAndFlush(argThat(invoice -> invoice.getPayment() == payment));
    }

    @Test
    void unsuccessfulCallbackMarksPaymentFailedWithoutIssuingInvoice() {
        var owner = User.builder().id("owner").build();
        var payment = Payment.builder().status(PaymentStatus.PENDING).amount(BigDecimal.valueOf(100)).build();
        when(payments.findLandlordIdByReference("reference")).thenReturn(Optional.of("owner"));
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(owner));
        when(payments.findByMerchantOrderId("reference")).thenReturn(Optional.of(payment));
        var callback = signedCallback("10000");
        callback.set("vnp_ResponseCode", "24");
        callback.set("vnp_TransactionStatus", "02");
        callback.set("vnp_SecureHash", signer.sign(callback.toSingleValueMap()));

        assertThat(service.processIpn(callback).code()).isEqualTo("00");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verify(payments).saveAndFlush(payment);
        verifyNoInteractions(invoices, subscriptions, boosts);
    }

    @ParameterizedTest
    @CsvSource({"vnp_ResponseCode,bad,99", "vnp_TransactionStatus,bad,99",
            "vnp_TransactionNo,0,99", "vnp_PayDate,bad,99", "vnp_CurrCode,USD,04"})
    void signedIpnWithInvalidMetadataCannotWritePayment(String field, String value, String expectedCode) {
        var payment = queryPayment();
        var callback = signedCallback("10000");
        callback.set("vnp_ResponseCode", "00");
        callback.set("vnp_TransactionStatus", "00");
        callback.set("vnp_TransactionNo", "12345");
        callback.set("vnp_PayDate", "20260101000000");
        callback.set(field, value);
        callback.set("vnp_SecureHash", signer.sign(callback.toSingleValueMap()));

        assertThat(service.processIpn(callback).code()).isEqualTo(expectedCode);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(payments, never()).saveAndFlush(any());
        verifyNoInteractions(boosts, invoices);
    }

    @Test
    void signerRequiresMerchantCredentialsBeforeUsingVnPay() {
        var signer = new VnPaySigner(new VnPayConfig("TEST", "", "https://example.test/pay",
                "https://example.test/return", "", ""));

        assertError(VNPAY_NOT_CONFIGURED, () -> signer.sign(Map.of("vnp_Amount", "10000")));
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class, names = {"SUCCESS", "REFUNDED"})
    void queryReturnsFinalLocalPaymentWithoutCallingProvider(PaymentStatus status) {
        var payments = Mockito.mock(PaymentService.class);
        var provider = Mockito.mock(VnPayQueryClient.class);
        var payment = Mockito.mock(PaymentResponse.class);
        when(payments.getQuerySnapshot("owner", "payment", false)).thenReturn(snapshot(status));
        when(payments.getById("owner", "payment", false)).thenReturn(payment);

        var result = new PaymentQueryServiceImpl(payments, provider).check("owner", "payment", false);

        assertThat(result.payment()).isSameAs(payment);
        assertThat(result.providerResponseCode()).isNull();
        verifyNoInteractions(provider);
    }

    @Test
    void queryForPendingPaymentAppliesVerifiedProviderResult() {
        var payments = Mockito.mock(PaymentService.class);
        var provider = Mockito.mock(VnPayQueryClient.class);
        var pending = snapshot(PaymentStatus.PENDING);
        var verified = Map.of("vnp_ResponseCode", "00", "vnp_TransactionStatus", "00");
        var payment = Mockito.mock(PaymentResponse.class);
        when(payments.getQuerySnapshot("owner", "payment", false)).thenReturn(pending);
        when(provider.query(pending)).thenReturn(verified);
        when(payments.applyQueryResult("owner", "payment", false, verified)).thenReturn(payment);

        var result = new PaymentQueryServiceImpl(payments, provider).check("owner", "payment", false);

        assertThat(result.payment()).isSameAs(payment);
        assertThat(result.providerResponseCode()).isEqualTo("00");
        assertThat(result.providerTransactionStatus()).isEqualTo("00");
    }

    @Test
    void appliesSuccessfulQueryResultOnlyOnce() {
        var payment = queryPayment();
        when(boosts.applyPaidBoost("owner", "boost")).thenReturn(true);
        var data = verifiedQuery("00");

        service.applyQueryResult("owner", "payment", false, data);
        service.applyQueryResult("owner", "payment", false, data);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(payment.getProviderTxnId()).isEqualTo("12345");
        assertThat(payment.getPaidAt()).isEqualTo(LocalDateTime.now(clock));
        verify(boosts).applyPaidBoost("owner", "boost");
        verify(invoices).saveAndFlush(argThat(invoice -> invoice.getPayment() == payment));
    }

    @Test
    void providerCancellationMarksPendingPaymentFailed() {
        var payment = queryPayment();

        service.applyQueryResult("owner", "payment", false, verifiedQuery("02"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verify(payments).saveAndFlush(payment);
        verify(invoices, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @CsvSource({"vnp_Amount,10001", "vnp_TmnCode,OTHER", "vnp_TransactionType,02",
            "vnp_ResponseCode,99", "vnp_TransactionNo,0", "vnp_PayDate,invalid"})
    void rejectsMismatchedOrMalformedQueryFields(String field, String value) {
        var payment = queryPayment();
        var data = verifiedQuery("00");
        data.put(field, value);

        assertError(VNPAY_QUERY_INVALID, () -> service.applyQueryResult("owner", "payment", false, data));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(payments, never()).saveAndFlush(any());
        verifyNoInteractions(boosts, invoices);
    }

    @Test
    void queryCannotApplyResultToAnotherOwnersPayment() {
        when(payments.findLandlordIdByReference("reference")).thenReturn(Optional.of("owner"));

        assertError(PAYMENT_NOT_FOUND, () -> service.applyQueryResult("other", "payment", false,
                verifiedQuery("00")));

        verifyNoInteractions(users, boosts, invoices);
    }

    private Payment queryPayment() {
        var owner = User.builder().id("owner").build();
        var boost = BoostServicePackageSubscription.builder().id("boost").build();
        var payment = Payment.builder().id("payment").merchantOrderId("reference").landlord(owner)
                .boostSubscription(boost).type(PaymentType.BOOST_PACKAGE).paymentMethod(PaymentMethod.VNPAY)
                .amount(BigDecimal.valueOf(100)).status(PaymentStatus.PENDING)
                .expiresAt(LocalDateTime.now(clock).plusMinutes(15)).build();
        when(payments.findLandlordIdByReference("reference")).thenReturn(Optional.of("owner"));
        when(users.findByIdForUpdate("owner")).thenReturn(Optional.of(owner));
        when(payments.findByMerchantOrderId("reference")).thenReturn(Optional.of(payment));
        return payment;
    }

    @Test
    void ownerQuerySnapshotUsesLegacyCreationTimeAndRejectsOtherMethods() {
        var date = LocalDateTime.now(clock);
        var payment = Payment.builder().id("payment").merchantOrderId("reference").status(PaymentStatus.PENDING)
                .amount(BigDecimal.TEN).createdAt(date).paymentMethod(PaymentMethod.VNPAY).build();
        when(payments.findByIdAndLandlord_Id("payment", "owner")).thenReturn(Optional.of(payment));

        assertThat(service.getQuerySnapshot("owner", "payment", false)).isEqualTo(
                new PaymentQuerySnapshot("payment", "reference", BigDecimal.TEN, date, PaymentStatus.PENDING));
        payment.setPaymentMethod(PaymentMethod.BANK_TRANSFER);
        assertError(INVALID_PAYMENT_REFERENCE, () -> service.getQuerySnapshot("owner", "payment", false));
    }

    @Test
    void invoiceLookupRequiresVisiblePaymentAndExistingInvoice() {
        var payment = Payment.builder().id("payment").build();
        when(payments.findByIdAndLandlord_Id("payment", "owner")).thenReturn(Optional.of(payment));
        assertError(INVOICE_NOT_FOUND, () -> service.getInvoice("owner", "payment", false));
        assertError(PAYMENT_NOT_FOUND, () -> service.getInvoice("other", "payment", false));

        var invoice = Invoice.builder().payment(payment).build();
        var response = Mockito.mock(InvoiceResponse.class);
        when(invoices.findByPayment_Id("payment")).thenReturn(Optional.of(invoice));
        when(mapper.toResponse(invoice)).thenReturn(response);
        assertThat(service.getInvoice("owner", "payment", false)).isSameAs(response);
    }

    @Test
    void paymentListsUseSeparateQueriesAndClampPagination() {
        var sort = Sort.by(Sort.Direction.DESC, "createdAt", "id");
        var ownerPage = PageRequest.of(0, 100, sort);
        var reviewPage = PageRequest.of(1, 1, sort);
        var payment = Payment.builder().id("payment").build();
        var response = Mockito.mock(PaymentResponse.class);
        when(payments.findByLandlord_Id("owner", ownerPage)).thenReturn(new PageImpl<>(List.of(payment), ownerPage, 1));
        when(payments.findByRequiresReviewTrue(reviewPage)).thenReturn(Page.empty(reviewPage));
        when(payments.findAll(ownerPage)).thenReturn(Page.empty(ownerPage));
        when(mapper.toResponse(payment, null)).thenReturn(response);

        assertThat(service.getHistory("owner", -1, 101).getData()).containsExactly(response);
        assertThat(service.getReviewQueue(1, 0).getCurrentPage()).isEqualTo(1);
        assertThat(service.getAllPayments(0, 100).getTotalElements()).isZero();
    }

    @Test
    void browserReturnValidatesSignatureWithoutWritingPayment() {
        var callback = signedCallback("10000");
        assertThat(service.verifyReturn(callback).merchantOrderId()).isEqualTo("reference");
        callback.set("vnp_TxnRef", "other");
        assertThat(service.verifyReturn(callback).signatureValid()).isFalse();
        assertThat(service.verifyReturn(callback).merchantOrderId()).isNull();
        verifyNoInteractions(payments, invoices);
    }

    private Map<String, String> verifiedQuery(String status) {
        return new HashMap<>(Map.of("vnp_TxnRef", "reference", "vnp_ResponseCode", "00",
                "vnp_TransactionType", "01", "vnp_TmnCode", "TEST", "vnp_Amount", "10000",
                "vnp_TransactionStatus", status, "vnp_TransactionNo", "12345", "vnp_PayDate", "20260101000000"));
    }

    private PaymentQuerySnapshot snapshot(PaymentStatus status) {
        return new PaymentQuerySnapshot("payment", "reference", BigDecimal.valueOf(100),
                LocalDateTime.now(clock), status);
    }

    private LinkedMultiValueMap<String, String> signedCallback(String amount) {
        var parameters = new LinkedMultiValueMap<String, String>();
        parameters.add("vnp_TmnCode", "TEST");
        parameters.add("vnp_TxnRef", "reference");
        parameters.add("vnp_Amount", amount);
        parameters.add("vnp_SecureHash", signer.sign(parameters.toSingleValueMap()));
        return parameters;
    }
}
