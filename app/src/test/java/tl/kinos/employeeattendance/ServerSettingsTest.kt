package tl.kinos.employeeattendance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSettingsTest {
    private val origin = TrustedOrigin.httpsOrigin("https://attendance.example:8443")!!

    @Test
    fun normalizesOrigins() {
        assertEquals("https://attendance.example", TrustedOrigin.httpsOrigin(" HTTPS://Attendance.Example:443/// ")?.baseUrl)
        assertEquals("https://192.168.1.10:8443/m/", TrustedOrigin.httpsOrigin("https://192.168.1.10:8443/")?.entryUrl)
        assertEquals("https://[2001:db8::1]:8443", TrustedOrigin.httpsOrigin("https://[2001:db8::1]:8443")?.baseUrl)
        assertTrue(TrustedOrigin.httpsOrigin("https://[2001:0db8::1]")!!.matches("https://[2001:db8::1]/m/"))
    }

    @Test
    fun rejectsUnsafeAndMalformedOrigins() {
        listOf(
            "", "attendance.example", "http://attendance.example", "ftp://attendance.example",
            "https://user:pass@attendance.example", "https://attendance.example:",
            "https://attendance.example:0", "https://attendance.example:65536",
            "https://attendance.example:abc", "https://attendance.example/m/",
            "https://attendance.example/?", "https://attendance.example/#",
            "https://attendance.example/%2f", "https://attendance.example/../",
            "https://attendance.example\\@other.example", "https://attendance%2eexample",
            "https://127.1", "https://0177.0.0.1", "https://0x7f000001", "https://[fe80::1%25eth0]",
            "https://${"a".repeat(64)}.example",
        ).forEach { assertNull(it, TrustedOrigin.httpsOrigin(it)) }
    }

    @Test
    fun matchesOnlyTheExactOrigin() {
        assertTrue(origin.matches("https://ATTENDANCE.example:8443/login/?next=/m/"))
        listOf(
            "https://attendance.example/login/", "https://attendance.example:8444/",
            "http://attendance.example:8443/", "https://other.attendance.example:8443/",
            "https://attendance.example:8443@other.example/", "https://user@attendance.example:8443/",
        ).forEach { assertFalse(it, origin.matches(it)) }
    }

    @Test
    fun requiresDjangoLoginRedirectAndRecognizableLoginForm() {
        val expected = "https://attendance.example:8443/login/?next=/m/"
        assertEquals(expected, ServerProbe.loginRedirect(origin, 302, "/login/?next=/m/").toString())
        assertEquals(expected, ServerProbe.loginRedirect(origin, 302, expected).toString())
        assertNull(ServerProbe.loginRedirect(origin, 200, "/login/?next=/m/"))
        assertNull(ServerProbe.loginRedirect(origin, 401, null))
        assertNull(ServerProbe.loginRedirect(origin, 302, "https://attendance.example/login/?next=/m/"))
        assertNull(ServerProbe.loginRedirect(origin, 302, "//other.example/login/?next=/m/"))
        assertNull(ServerProbe.loginRedirect(origin, 302, "/login/?next=/other/"))
        assertFalse(ServerProbe.isLoginPage("<html>Welcome</html>"))
        assertTrue(ServerProbe.isLoginPage("""
            <h1>Employee Management System</h1>
            <input name="csrfmiddlewaretoken" type="hidden">
            <input name="username"><input name="password">
        """.trimIndent()))
    }
}
