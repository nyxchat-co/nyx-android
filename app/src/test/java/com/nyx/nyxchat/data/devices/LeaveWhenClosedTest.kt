package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.domain.account.DeleteAccountUseCase
import com.nyx.nyxchat.domain.devices.FakeCloser
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

class LeaveWhenClosedTest {

    @Test
    fun `only the closing of the very DID that was refused erases this device`() = runTest {
        val refused = "did:peer:mine"
        for ((closing, erases) in listOf(FakeCloser.of(refused) to 1, FakeCloser.of("did:peer:another") to 0, "not a closing".encodeToByteArray() to 0)) {
            val delete: DeleteAccountUseCase = mock()

            LeaveWhenClosed(FakeCloser(), { delete }).take(refused, closing)

            verify(delete, times(erases)).eraseOnly(null)
        }
    }
}
