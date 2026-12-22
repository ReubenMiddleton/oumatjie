package com.granify.app.auth

import com.google.android.gms.common.api.CommonStatusCodes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthFailureTest {
    @Test
    fun onlyAccountAndRegistrationProblems_areDefinitive() {
        listOf(CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT, CommonStatusCodes.DEVELOPER_ERROR)
            .forEach { assertTrue(isDefinitiveAuthFailure(it)) }
    }

    @Test
    fun connectionProblemsAndUnknownFailures_keepTheAccount() {
        listOf(CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT, CommonStatusCodes.INTERNAL_ERROR, null)
            .forEach { assertFalse(isDefinitiveAuthFailure(it)) }
    }
}
