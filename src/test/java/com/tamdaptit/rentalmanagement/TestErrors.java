package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.common.exception.AppException;
import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class TestErrors {
    private TestErrors() {}

    static void assertError(ErrorCode expected, Executable action) {
        assertEquals(expected, assertThrows(AppException.class, action).getErrorCode());
    }
}
