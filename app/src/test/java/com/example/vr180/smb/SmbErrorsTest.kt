package com.example.vr180.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.common.SMBRuntimeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException

class SmbErrorsTest {
    private fun api(status: NtStatus) = SMBApiException(status.value, SMB2MessageCommandCode.SMB2_CREATE, null)

    @Test fun connectionLevelFailuresAreLost() {
        assertTrue(isConnectionLost(SMBRuntimeException(TransportException(SocketException("Connection reset")))))
        assertTrue(isConnectionLost(TransportException(TimeoutException())))   // Request got no reply
        assertTrue(isConnectionLost(SMBRuntimeException("DiskShare has already been closed")))
        assertTrue(isConnectionLost(api(NtStatus.STATUS_NETWORK_NAME_DELETED)))
        assertTrue(isConnectionLost(api(NtStatus.STATUS_USER_SESSION_DELETED)))
    }

    @Test fun fileErrorsAndInterruptsAreNotLost() {
        assertFalse(isConnectionLost(api(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND)))
        assertFalse(isConnectionLost(api(NtStatus.STATUS_ACCESS_DENIED)))
        assertFalse(isConnectionLost(TransportException(InterruptedException())))   // ExoPlayer cancelled the load
        assertFalse(isConnectionLost(SocketTimeoutException("connect timed out")))  // Port probe: NAS unreachable, retrying would only double the wait
        assertFalse(isConnectionLost(java.net.ConnectException("Connection refused")))   // NAS off or wrong IP
        assertFalse(isConnectionLost(IOException("other")))
    }

    @Test fun retriesOnceAfterResetWhenConnectionLost() {
        var calls = 0
        var resets = 0
        val r = retryOnceIfConnectionLost({ resets++ }) {
            if (++calls == 1) throw SMBRuntimeException("DiskShare has already been closed")
            "ok"
        }
        assertEquals("ok", r)
        assertEquals(2, calls)
        assertEquals(1, resets)
    }

    @Test fun doesNotRetryOtherErrorsOrTwice() {
        var calls = 0
        val notFound = runCatching { retryOnceIfConnectionLost({}) { calls++; throw api(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND) } }
        assertTrue(notFound.isFailure)
        assertEquals(1, calls)
        calls = 0
        val e = runCatching { retryOnceIfConnectionLost({}) { calls++; throw TransportException("down") } }.exceptionOrNull()
        assertEquals(2, calls)
        assertTrue(e is TransportException)
    }
}
