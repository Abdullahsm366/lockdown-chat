package chat.lockdown.core

import kotlin.test.*

class ServerInfoTest {
    private val h = "ab".repeat(32)
    @Test fun qr() {
        val s = assertNotNull(ServerInfo.fromQr("http://192.168.1.5:7480/#id=$h&tls=7443&fp=$h&c=ABCD-EFGH&w=%D8%A8%D9%8A%D8%AA+1&p=a%26b%3D"))
        assertEquals("192.168.1.5", s.host); assertEquals(7443, s.tlsPort); assertEquals("\u0628\u064a\u062a 1", s.wifiSsid); assertEquals("a&b=", s.wifiPass)
        for (bad in listOf("", "hello", "http://x/#id=1", "http://1.2.3.4/#id=$h&tls=99999&fp=$h", "ftp://1.2.3.4/#id=$h&tls=1&fp=$h", "WIFI:S:x;;", "http://1.2.3.4/#id=%ZZ&tls=1&fp=$h"))
            assertNull(ServerInfo.fromQr(bad), bad)
    }
}
