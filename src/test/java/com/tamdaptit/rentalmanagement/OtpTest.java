package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.auth.entity.enums.OtpPurpose;
import com.tamdaptit.rentalmanagement.auth.service.impl.OtpServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;

import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OtpTest {
    private static final String EMAIL = "user@example.test";
    private static final OtpPurpose PURPOSE = OtpPurpose.EMAIL_VERIFY;
    private static final String OTP_KEY = "otp:EMAIL_VERIFY:" + EMAIL;
    private static final String COOLDOWN_KEY = "otp:cooldown:EMAIL_VERIFY:" + EMAIL;

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final OtpServiceImpl service = new OtpServiceImpl(redis);

    @Test
    void generatesFixedLengthCodeAndStoresSeparateExpiryAndCooldown() {
        when(redis.opsForValue()).thenReturn(values);
        ReflectionTestUtils.setField(service, "otpLength", 6);
        ReflectionTestUtils.setField(service, "expirationSeconds", 300L);
        ReflectionTestUtils.setField(service, "cooldownSeconds", 60L);

        String otp = service.generateAndSave(EMAIL, PURPOSE);

        assertThat(otp).matches("[0-9]{6}");
        verify(values).set(OTP_KEY, otp, Duration.ofMinutes(5));
        verify(values).set(COOLDOWN_KEY, "1", Duration.ofMinutes(1));
    }

    @Test
    void validOtpIsConsumedAndCannotBeVerifiedAgain() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(OTP_KEY)).thenReturn("123456", "123456", null);

        assertError(OTP_INVALID, () -> service.verify(EMAIL, "wrong", PURPOSE));
        verify(redis, never()).delete(OTP_KEY);
        service.verify(EMAIL, "123456", PURPOSE);
        verify(redis).delete(OTP_KEY);
        assertError(OTP_INVALID, () -> service.verify(EMAIL, "123456", PURPOSE));
    }

    @Test
    void cooldownIsScopedToOtpPurpose() {
        when(redis.hasKey(COOLDOWN_KEY)).thenReturn(true);
        assertError(OTP_TOO_MANY_REQUESTS, () -> service.checkCooldown(EMAIL, PURPOSE));
        service.checkCooldown(EMAIL, OtpPurpose.FORGOT_PASSWORD);
        verify(redis).hasKey("otp:cooldown:FORGOT_PASSWORD:" + EMAIL);
    }
}
