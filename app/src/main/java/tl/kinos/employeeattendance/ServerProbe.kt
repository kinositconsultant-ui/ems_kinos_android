package tl.kinos.employeeattendance

import java.io.IOException
import java.net.CookieHandler
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

internal object ServerProbe {
    enum class Result { COMPATIBLE, CONNECTION_FAILED, TLS_FAILED, UNEXPECTED_RESPONSE }

    fun test(origin: TrustedOrigin): Result {
        // WebView cookies are held separately. Also refuse to use an HTTP client
        // with a process-wide cookie handler, should one be introduced later.
        if (origin.scheme != "https" || CookieHandler.getDefault() != null) return Result.CONNECTION_FAILED
        return try {
            val entry = URI(origin.entryUrl)
            val login = request(entry) {
                loginRedirect(origin, responseCode, getHeaderField("Location"))
            } ?: return Result.UNEXPECTED_RESPONSE
            request(login) {
                if (responseCode != 200 || contentType?.substringBefore(';')?.trim()
                        ?.equals("text/html", ignoreCase = true) != true
                ) return@request Result.UNEXPECTED_RESPONSE
                val body = inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(64 * 1024)
                    var length = 0
                    while (length < buffer.size) {
                        val read = reader.read(buffer, length, buffer.size - length)
                        if (read == -1) break
                        length += read
                    }
                    String(buffer, 0, length)
                }
                if (isLoginPage(body)) Result.COMPATIBLE else Result.UNEXPECTED_RESPONSE
            }
        } catch (_: SSLException) {
            Result.TLS_FAILED
        } catch (_: IOException) {
            Result.CONNECTION_FAILED
        }
    }

    internal fun loginRedirect(origin: TrustedOrigin, status: Int, location: String?): URI? {
        if (status != 302 || location == null) return null
        val target = try {
            URI(origin.entryUrl).resolve(URI(location))
        } catch (_: java.net.URISyntaxException) {
            return null
        }
        return target.takeIf {
            origin.matches(it.toString()) && it.rawPath == "/login/" &&
                it.query == "next=/m/" && it.rawFragment == null
        }
    }

    internal fun isLoginPage(body: String): Boolean =
        listOf("Employee Management System", "csrfmiddlewaretoken", "name=\"username\"",
            "name=\"password\"").all(body::contains)

    private fun <T> request(url: URI, read: HttpsURLConnection.() -> T): T {
        val connection = url.toURL().openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "text/html")
            connection.read()
        } finally {
            connection.disconnect()
        }
    }
}
