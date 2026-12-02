package com.tamdaptit.rentalmanagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tamdaptit.rentalmanagement.payment.config.VnPayConfig;
import com.tamdaptit.rentalmanagement.payment.dto.response.PaymentQuerySnapshot;
import com.tamdaptit.rentalmanagement.payment.entity.enums.PaymentStatus;
import com.tamdaptit.rentalmanagement.payment.service.VnPayQueryClient;
import com.tamdaptit.rentalmanagement.payment.service.VnPaySigner;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class VnPayQueryClientTest {
    private static final List<String> SIGNED_FIELDS = List.of("vnp_ResponseId", "vnp_Command",
            "vnp_ResponseCode", "vnp_Message", "vnp_TmnCode", "vnp_TxnRef", "vnp_Amount", "vnp_BankCode",
            "vnp_PayDate", "vnp_TransactionNo", "vnp_TransactionType", "vnp_TransactionStatus", "vnp_OrderInfo",
            "vnp_PromotionCode", "vnp_PromotionAmount");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    private static final PaymentQuerySnapshot PAYMENT = new PaymentQuerySnapshot("payment", "reference",
            BigDecimal.TEN, LocalDateTime.now(CLOCK), PaymentStatus.PENDING);
    private final ObjectMapper mapper = new ObjectMapper();
    private final VnPayConfig config = new VnPayConfig("TEST", "local-secret", "https://example.test/pay",
            "https://example.test/return", "https://example.test/query", "127.0.0.1");
    private final VnPaySigner signer = new VnPaySigner(config);
    private final HttpClient http = mock(HttpClient.class);
    private final VnPayQueryClient client = new VnPayQueryClient(config, signer, mapper, CLOCK);

    VnPayQueryClientTest() {
        ReflectionTestUtils.setField(client, "http", http);
    }

    @Test
    void verifiedQueryReturnsSignedProviderFields() throws Exception {
        respond(200, mapper.writeValueAsString(signedResponse("reference")));

        var result = client.query(PAYMENT);

        assertThat(result).containsEntry("vnp_TxnRef", "reference")
                .containsEntry("vnp_Amount", "1000").containsEntry("vnp_TransactionStatus", "00");
    }

    @Test
    void validSignatureWithDifferentReferenceIsRejected() throws Exception {
        respond(200, mapper.writeValueAsString(signedResponse("wrong-reference")));

        assertError(VNPAY_QUERY_INVALID, () -> client.query(PAYMENT));
    }

    @Test
    void malformedResponseAndHttpFailureHaveDistinctErrorCodes() throws Exception {
        respond(200, "[]");
        assertError(VNPAY_QUERY_INVALID, () -> client.query(PAYMENT));
        respond(503, "{}");
        assertError(VNPAY_QUERY_FAILED, () -> client.query(PAYMENT));
    }

    @Test
    void unsignedProviderErrorIsReportedAsFailedQuery() throws Exception {
        respond(200, mapper.writeValueAsString(Map.of("vnp_ResponseCode", "91", "vnp_Message", "No record")));

        assertError(VNPAY_QUERY_FAILED, () -> client.query(PAYMENT));
    }

    @Test
    void rejectsNonScalarFieldsAndMalformedJson() throws Exception {
        respond(200, "{\"vnp_ResponseCode\":false}");
        assertError(VNPAY_QUERY_INVALID, () -> client.query(PAYMENT));
        respond(200, "{");
        assertError(VNPAY_QUERY_FAILED, () -> client.query(PAYMENT));
    }

    @Test
    void transportInterruptionPreservesInterruptFlag() throws Exception {
        when(http.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenThrow(new InterruptedException());
        try {
            assertError(VNPAY_QUERY_FAILED, () -> client.query(PAYMENT));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private Map<String, String> signedResponse(String reference) {
        var fields = new LinkedHashMap<>(Map.of("vnp_Command", "querydr", "vnp_ResponseCode", "00",
                "vnp_TmnCode", "TEST", "vnp_TxnRef", reference, "vnp_Amount", "1000",
                "vnp_TransactionType", "01", "vnp_TransactionStatus", "00"));
        var signatureInput = String.join("|", SIGNED_FIELDS.stream()
                .map(field -> fields.getOrDefault(field, "")).toList());
        fields.put("vnp_SecureHash", signer.signData(signatureInput));
        return fields;
    }

    private void respond(int status, String body) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(http.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(response);
    }
}
