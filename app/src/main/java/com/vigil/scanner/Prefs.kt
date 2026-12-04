package com.vigil.scanner

import android.content.Context

data class Creds(val url: String, val phoneId: String, val token: String, val fp: String, val role: String) {
    val isAdmin get() = role == "admin"
}

/** Everything the phone keeps. Private app storage, no backup. The token never leaves the phone except as a signature. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("vigil", Context.MODE_PRIVATE)

    fun creds(): Creds? {
        val u = p.getString("url", null); val id = p.getString("phone_id", null)
        val t = p.getString("token", null); val f = p.getString("fp", null)
        if (u.isNullOrBlank() || id.isNullOrBlank() || t.isNullOrBlank() || f.isNullOrBlank()) return null
        return Creds(u, id, t, f, p.getString("role", "scanner") ?: "scanner")
    }

    fun saveCreds(c: Creds) {
        p.edit().putString("url", c.url).putString("phone_id", c.phoneId).putString("token", c.token)
            .putString("fp", c.fp).putString("role", c.role).commit()
    }

    fun clearCreds() {
        p.edit().remove("url").remove("phone_id").remove("token").remove("fp").remove("role").commit()
    }

    var capture: Boolean
        get() = p.getBoolean("capture", false)
        set(v) { p.edit().putBoolean("capture", v).apply() }

    /** 0 quiet, 1 normal, 2 loud */
    var volume: Int
        get() = p.getInt("volume", 1).coerceIn(0, 2)
        set(v) { p.edit().putInt("volume", v.coerceIn(0, 2)).apply() }

    var lastUrl: String
        get() = p.getString("last_url", "") ?: ""
        set(v) { p.edit().putString("last_url", v).apply() }

    // ---- app PIN (guards the admin area on this phone)
    fun hasPin() = !p.getString("pin_hash", null).isNullOrEmpty()

    fun setPin(pin: String) {
        val salt = Crypto.randomHex(16)
        p.edit().putString("pin_salt", salt).putString("pin_hash", Crypto.pinHash(pin, salt))
            .putInt("pin_fails", 0).putLong("pin_lock_until", 0L).commit()
    }

    /** Seconds left in a lockout, 0 if none. */
    fun pinLockLeft(now: Long = System.currentTimeMillis()): Int {
        val left = p.getLong("pin_lock_until", 0L) - now
        return if (left > 0) ((left + 999) / 1000).toInt() else 0
    }

    /** True if correct. 5 wrong tries lock the PIN pad for 60 seconds. */
    fun checkPin(pin: String): Boolean {
        if (pinLockLeft() > 0) return false
        val salt = p.getString("pin_salt", null); val h = p.getString("pin_hash", null)
        val ok = salt != null && h != null && Crypto.pinHash(pin, salt) == h
        if (ok) { p.edit().putInt("pin_fails", 0).commit(); return true }
        val fails = p.getInt("pin_fails", 0) + 1
        val e = p.edit()
        if (fails >= 5) e.putInt("pin_fails", 0).putLong("pin_lock_until", System.currentTimeMillis() + 60_000L)
        else e.putInt("pin_fails", fails)
        e.commit()
        return false
    }
}
