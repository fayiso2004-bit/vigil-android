package com.vigil.scanner

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

const val API = 2
const val APP_VERSION = "0.3.1"

enum class Why { UNREACHABLE, PINNED, REVOKED, CLOCK, UNAUTH, FORBIDDEN, BADCODE, RATE, BAD, SERVER }

sealed interface Res {
    data class Ok(val j: JSONObject) : Res
    data class Err(val kind: Why, val msg: String, val retry: Int = 0) : Res
}

sealed interface Answer {
    data class Ok(val allowed: Boolean, val reason: String) : Answer
    data object Ignored : Answer
    data class Down(val why: String) : Answer
    data class Problem(val why: Why) : Answer
}

/** The terminal's certificate is self-made. We do not trust any authority: we trust one fingerprint,
 *  learned while pairing (the pairing proof binds the code to it) and checked on every connection. */
private class Pin(private val want: String?, private val seen: Array<String?>) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
        val fp = Crypto.sha256(leaf.encoded)
        seen[0] = fp
        if (want != null && !MessageDigest.isEqual(fp.toByteArray(), want.toByteArray()))
            throw CertificateException("fingerprint changed")
    }
    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
}

/** Talks to the Pi. The phone only sends the raw code. The Pi decides. Anything odd means not allowed. */
object PiClient {
    private fun isCert(e: Throwable): Boolean {
        var t: Throwable? = e
        var n = 0
        while (t != null && n < 8) { if (t is CertificateException) return true; t = t.cause; n++ }
        return false
    }

    private fun parse(code: Int, text: String): Res {
        val j = try { JSONObject(text) } catch (e: Exception) { null }
        if (code in 200..299) {
            return if (j != null) Res.Ok(j) else Res.Err(Why.SERVER, "Unreadable answer from the terminal")
        }
        val err = j?.optString("error", "") ?: ""
        return when (code) {
            401 -> when (err) {
                "revoked", "unknown_phone" -> Res.Err(Why.REVOKED, "This phone was removed")
                "clock_skew" -> Res.Err(Why.CLOCK, "Phone and terminal clocks differ")
                "replay" -> Res.Err(Why.SERVER, "Request repeated, try again")   // transient, never "phone removed"
                else -> Res.Err(Why.UNAUTH, "The terminal did not accept this phone")
            }
            403 -> if (err == "bad_code") Res.Err(Why.BADCODE, "Wrong or expired code")
                   else Res.Err(Why.FORBIDDEN, "This phone is not an admin phone")
            429 -> Res.Err(Why.RATE, "Too many tries", j?.optInt("retry_after", 60) ?: 60)
            400 -> Res.Err(Why.BAD, j?.optString("detail", "") ?: "Bad request")
            else -> Res.Err(Why.SERVER, "Terminal error $code")
        }
    }

    private fun exec(
        base: String, method: String, path: String, body: ByteArray?, headers: Map<String, String>,
        want: String?, seen: Array<String?>, connectMs: Int, readMs: Int,
    ): Res {
        var c: HttpURLConnection? = null
        return try {
            c = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
            if (c is HttpsURLConnection) {
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(Pin(want, seen)), SecureRandom())
                c.sslSocketFactory = ctx.socketFactory
                c.hostnameVerifier = HostnameVerifier { _, _ -> true }   // identity is the pinned fingerprint
            }
            c.connectTimeout = connectMs; c.readTimeout = readMs
            c.requestMethod = method; c.instanceFollowRedirects = false
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            parse(code, text)
        } catch (e: Exception) {
            if (isCert(e)) Res.Err(Why.PINNED, "The terminal's certificate is not the one this phone paired with")
            else Res.Err(Why.UNREACHABLE, "Terminal not reachable")
        } finally {
            try { c?.disconnect() } catch (e: Exception) { }
        }
    }

    /** A signed request. [path] includes the query and is signed exactly as sent. */
    fun call(c: Creds, method: String, path: String, body: JSONObject? = null, readMs: Int = 4000): Res {
        val bytes = body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val ts = (System.currentTimeMillis() / 1000).toString()
        val nonce = Crypto.nonce()
        val sig = Crypto.sign(c.token, method, path, ts, nonce, bytes)
        val h = mapOf("X-Vigil-Phone" to c.phoneId, "X-Vigil-Ts" to ts, "X-Vigil-Nonce" to nonce, "X-Vigil-Sig" to sig)
        return exec(c.url, method, path, if (method == "POST") bytes else null, h, c.fp, arrayOfNulls<String>(1), 2000, readMs)
    }

    /** Pairs with a one-time code. On success the result holds phone_id, token, role and fp. */
    fun pair(base: String, code: String, name: String): Res {
        val seen = arrayOfNulls<String>(1)
        val first = exec(base, "GET", "/health", null, emptyMap(), null, seen, 3000, 3000)
        if (first is Res.Err) return first
        val fp = seen[0] ?: return Res.Err(Why.UNREACHABLE, "The address must start with https://")
        val nonce = Crypto.nonce()
        val body = JSONObject().put("name", name).put("nonce", nonce)
            .put("proof", Crypto.pairProof(code, fp, nonce, name)).toString().toByteArray(Charsets.UTF_8)
        val r = exec(base, "POST", "/pair", body, emptyMap(), fp, arrayOfNulls<String>(1), 3000, 6000)
        if (r is Res.Ok) r.j.put("fp", fp)
        return r
    }

    fun scan(c: Creds, code: String): Answer {
        return when (val r = call(c, "POST", "/scan", JSONObject().put("code", code).put("source", "phone"), 6000)) {
            is Res.Ok -> {
                val why = r.j.optString("reason", "")
                when (r.j.optString("result")) {
                    "allowed" -> Answer.Ok(true, why)
                    "rejected" -> Answer.Ok(false, why)
                    "ignored" -> Answer.Ignored
                    else -> Answer.Down("Unexpected answer")
                }
            }
            is Res.Err -> when (r.kind) {
                Why.REVOKED, Why.UNAUTH, Why.CLOCK, Why.PINNED -> Answer.Problem(r.kind)
                else -> Answer.Down(r.msg)
            }
        }
    }

    suspend fun api(c: Creds, method: String, path: String, body: JSONObject? = null): Res =
        withContext(Dispatchers.IO) { call(c, method, path, body, 8000) }
}
