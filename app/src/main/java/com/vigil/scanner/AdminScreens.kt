package com.vigil.scanner

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun errLine(e: Res.Err): String = when (e.kind) {
    Why.UNREACHABLE -> e.msg.ifBlank { "Terminal not reachable" }
    Why.FORBIDDEN -> "This phone is not an admin phone"
    Why.RATE -> "Too many tries. Wait ${e.retry} seconds."
    Why.REVOKED -> "This phone was removed from the terminal"
    Why.PINNED -> "The terminal's certificate changed"
    else -> e.msg
}

fun fmtTime(ts: Long): String =
    if (ts <= 0L) "Never" else SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault()).format(Date(ts * 1000))

fun fmtFull(ts: Long): String = SimpleDateFormat("dd MMM yyyy HH:mm", Locale.getDefault()).format(Date(ts * 1000))

/** "2026-12-31" + "14:30" in this phone's time zone -> seconds since 1970. Throws if it is not exactly that shape. */
fun parseDateTime(d: String, t: String): Long {
    val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    f.isLenient = false
    val text = d.trim() + " " + t.trim()
    val pos = java.text.ParsePosition(0)
    val x = f.parse(text, pos)
    if (x == null || pos.index != text.length) throw IllegalArgumentException("bad date")
    return x.time / 1000
}

fun fmtDay(ts: Long): String = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(ts * 1000))

fun fmtUptime(s: Long): String = when {
    s < 90 -> "$s s"
    s < 5400 -> "${s / 60} min"
    s < 172800 -> "${s / 3600} h ${(s % 3600) / 60} min"
    else -> "${s / 86400} days"
}

/** Reads a JSON array of objects. */
fun objs(a: org.json.JSONArray?): List<JSONObject> {
    val l = ArrayList<JSONObject>()
    if (a != null) for (i in 0 until a.length()) a.optJSONObject(i)?.let { l.add(it) }
    return l
}

@Composable
fun Warn(text: String) {
    val p = LocalPal.current
    Row(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Dot(C.caution); Spacer(Modifier.width(10.dp)); T(text, 15.sp, p.text)
    }
}

@Composable
fun Rule() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LocalPal.current.line))
}

@Composable
fun Stat(label: String, value: String, dot: Color? = null) {
    val p = LocalPal.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Lbl(label, Modifier.weight(1f))
        if (dot != null) { Dot(dot); Spacer(Modifier.width(8.dp)) }
        T(value, 16.sp, p.text, tnum = true)
    }
}

// ---------------------------------------------------------------- PIN

@Composable
fun RowScope.Key(label: String, desc: String, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPal.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    Box(
        Modifier.weight(1f).height(64.dp).padding(4.dp)
            .background(if (pressed) p.line else p.card, RoundedCornerShape(4.dp))
            .border(1.dp, p.line, RoundedCornerShape(4.dp))
            .clickable(interactionSource = src, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) { T(label, 26.sp, p.text.copy(alpha = if (enabled) 1f else 0.4f), Heavy, tnum = true) }
}

@Composable
fun PinScreen(prefs: Prefs, setMode: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf("") }
    var lock by remember { mutableStateOf(prefs.pinLockLeft()) }
    LaunchedEffect(lock) { if (lock > 0) { delay(1000); lock = prefs.pinLockLeft() } }

    fun submit() {
        if (pin.length < 4) { msg = "Use 4 to 8 digits."; return }
        if (setMode) {
            val f = first
            if (f == null) { first = pin; pin = ""; msg = "" }
            else if (f == pin) { prefs.setPin(pin); onDone() }
            else { first = null; pin = ""; msg = "The two PINs differ. Start again." }
        } else {
            if (prefs.checkPin(pin)) onDone()
            else { pin = ""; lock = prefs.pinLockLeft(); msg = if (lock > 0) "Too many tries." else "Wrong PIN." }
        }
    }

    val title = if (setMode) "Set PIN" else "Admin PIN"
    val prompt = when {
        !setMode -> "Enter your PIN to open the admin area."
        first == null -> "Choose a PIN of 4 to 8 digits. It guards the admin area on this phone."
        else -> "Enter the same PIN again."
    }
    Page(title, onBack) {
        Note(prompt)
        Gap(20)
        Row(
            Modifier.fillMaxWidth().height(32.dp).semantics { contentDescription = "${pin.length} digits entered" },
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        ) {
            for (i in 0 until 8) {
                val on = i < pin.length
                Box(Modifier.padding(horizontal = 6.dp).size(14.dp)
                    .background(if (on) LocalPal.current.text else LocalPal.current.line))
            }
        }
        Gap(8)
        if (lock > 0) Warn("Locked. Try again in $lock seconds.")
        else if (msg.isNotEmpty()) Warn(msg)
        Gap(16)
        val en = lock == 0
        fun add(d: String) { if (pin.length < 8) pin += d }
        for (row in listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))) {
            Row(Modifier.fillMaxWidth()) { for (d in row) Key(d, d, en) { add(d) } }
        }
        Row(Modifier.fillMaxWidth()) {
            Key("DEL", "Delete", en) { if (pin.isNotEmpty()) pin = pin.dropLast(1) }
            Key("0", "0", en) { add("0") }
            Key("OK", "Confirm", en) { submit() }
        }
    }
}

// ---------------------------------------------------------------- Dashboard

@Composable
fun AdminHome(c: Creds, status: JSONObject?, linkUp: Boolean?, onRefresh: () -> Unit, go: (Dest) -> Unit, onBack: () -> Unit) {
    LaunchedEffect(Unit) { onRefresh() }
    Page("Admin", onBack) {
        val s = status
        if (s == null) {
            Card {
                T(if (linkUp == false) "TERMINAL NOT REACHABLE" else "CHECKING TERMINAL", 24.sp, LocalPal.current.text, Heavy)
                Gap(6)
                Note(if (linkUp == false) "Check that the terminal has power and that this phone is on the same Wi-Fi."
                     else "One moment.")
            }
        } else {
            val clockOk = s.optBoolean("clock_ok", true)
            val today = s.optJSONObject("scans_today")
            val mode = s.optString("mode", "")
            Card {
                Stat("Terminal", "Connected", C.allow)
                Rule()
                Stat("Clock", if (clockOk) "Correct" else "Wrong", if (clockOk) C.allow else C.caution)
                Rule()
                if (!s.optBoolean("log_ok", true)) {
                    Stat("Scan log", "Cannot be saved. Check the SD card.", C.caution)
                    Rule()
                }
                Stat("Rule", if (mode == "age") "Age ${s.optInt("min_age", 18)} and over" else "Allowed list")
                Rule()
                Stat("Allowed list", "${s.optInt("allowed_count", 0)} entries")
                Rule()
                Stat("Scans today", "${today?.optInt("allowed", 0) ?: 0} allowed, ${today?.optInt("rejected", 0) ?: 0} rejected")
                Rule()
                Stat("Phones", "${s.optInt("phones", 0)} paired")
                Rule()
                Stat("Door lock", if (s.optBoolean("relay", true)) "Unlock time ${s.optDouble("unlock_seconds", 0.0)} s" else "None set up")
                Rule()
                Stat("Hardware", if (s.optString("hardware") == "real") "Real" else "Simulated")
                Rule()
                Stat("Camera check", when (s.optString("face")) { "presence" -> "Face must be present"; "match" -> "Face match, staff decide"; else -> "Off" })
                Rule()
                Stat("Bluetooth gun", when (s.optString("gun")) { "connected" -> "Connected"; "waiting" -> "Waiting"; else -> "Off" })
                Rule()
                Stat("Uptime", fmtUptime(s.optLong("uptime_s", 0L)))
                Rule()
                Stat("Versions", "Terminal ${s.optString("version")}, app $APP_VERSION")
            }
        }
        Gap(12)
        Btn("REFRESH", onClick = onRefresh)
        Gap(20)
        if (c.isAdmin) {
            Btn("RECENT SCANS", filled = true) { go(Dest.SCANS) }
            Gap(10)
            Btn("ALLOWED LIST") { go(Dest.ALLOWED) }
            Gap(10)
            Btn("PHONES") { go(Dest.PHONES) }
            Gap(10)
            Btn("HARDWARE TEST") { go(Dest.TEST) }
            Gap(10)
        } else {
            Note("This phone can scan only. The admin screens need an admin phone.")
            Gap(10)
        }
        Btn("SETTINGS") { go(Dest.SETTINGS) }
        Gap(10)
        Btn("ABOUT") { go(Dest.ABOUT) }
    }
}

// ---------------------------------------------------------------- Scans

@Composable
fun ScansScreen(c: Creds, onBack: () -> Unit) {
    var items by remember { mutableStateOf<List<JSONObject>?>(null) }
    var err by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(tick) {
        while (true) {
            when (val r = PiClient.api(c, "GET", "/scans?limit=100")) {
                is Res.Ok -> { items = objs(r.j.optJSONArray("scans")); err = "" }
                is Res.Err -> err = errLine(r)
            }
            delay(5000)
        }
    }
    Page("Recent scans", onBack) {
        val p = LocalPal.current
        Btn("REFRESH", onClick = { tick++ })
        Gap(12)
        if (err.isNotEmpty()) { Warn(err); Gap(12) }
        val l = items
        if (l == null) {
            if (err.isEmpty()) Note("Loading.")
        } else if (l.isEmpty()) {
            Card {
                T("NO SCANS YET", 24.sp, p.text, Heavy)
                Gap(6)
                Note("Scans appear here as they happen.")
            }
        } else {
            for (j in l) {
                val res = j.optString("result")
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (res == "allowed") C.allow else C.reject)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        T(j.optString("reason"), 16.sp, p.text)
                        T(fmtTime(j.optLong("ts")) + "  " + j.optString("source") + "  " + j.optString("phone", ""), 12.sp, p.sub, tnum = true)
                    }
                    T(res.uppercase(), 16.sp, p.text, Heavy, spacing = 1.sp)
                }
                Rule()
            }
        }
    }
}

// ---------------------------------------------------------------- Allowed list

fun parseDay(s: String, endOfDay: Boolean): Long? {
    val t = s.trim()
    if (t.isEmpty()) return null
    val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    f.isLenient = false
    val pos = java.text.ParsePosition(0)
    val d = f.parse(t, pos)
    if (d == null || pos.index != t.length) throw IllegalArgumentException("bad date")
    return d.time / 1000 + if (endOfDay) 86399 else 0
}

@Composable
fun AllowedScreen(c: Creds, mode: String, onPick: () -> Unit, onBack: () -> Unit) {
    val ctx: Context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<JSONObject>?>(null) }
    var count by remember { mutableStateOf(0) }
    var err by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var from by remember { mutableStateOf("") }
    var until by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<JSONObject?>(null) }
    var more by remember { mutableStateOf(false) }

    LaunchedEffect(tick) {
        when (val r = PiClient.api(c, "GET", "/allowed?limit=200")) {
            is Res.Ok -> { items = objs(r.j.optJSONArray("items")); count = r.j.optInt("count", 0); err = "" }
            is Res.Err -> err = errLine(r)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true; msg = ""
                val bytes = try { withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } } }
                            catch (e: Exception) { null }
                if (bytes == null) msg = "Could not read that file."
                else if (bytes.size > 400_000) msg = "That file is too big. The limit is 400 KB."
                else {
                    when (val r = PiClient.api(c, "POST", "/allowed/import", JSONObject().put("csv", String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")))) {
                        is Res.Ok -> { msg = "Imported ${r.j.optInt("imported")}, skipped ${r.j.optInt("skipped")}."; tick++ }
                        is Res.Err -> msg = errLine(r)
                    }
                }
                busy = false
            }
        }
    }
    BackHandler(enabled = adding) { adding = false }

    Box(Modifier.fillMaxSize()) {
        if (adding) {
            Page("Add ID", { adding = false }) {
                Note("In list mode the code must be exactly what the scanner reads. Use capture mode to see it.")
                Gap(16)
                Field(code, { code = it }, "ID code", "", KeyboardType.Ascii, mono = true)
                Gap(12)
                Field(label, { label = it }, "Label (optional)", "Name or note")
                Gap(12)
                Field(from, { from = it }, "Valid from (optional)", "2026-12-31", KeyboardType.Ascii, mono = true)
                Gap(12)
                Field(until, { until = it }, "Valid until (optional)", "2027-12-31", KeyboardType.Ascii, mono = true)
                Gap(20)
                Btn(if (busy) "SAVING" else "SAVE", filled = true, enabled = !busy) {
                    val dates: Pair<Long?, Long?>? =
                        try { Pair(parseDay(from, false), parseDay(until, true)) } catch (e: Exception) { null }
                    if (code.isBlank()) {
                        msg = "Enter the ID code."
                    } else if (dates == null) {
                        msg = "Dates must look like 2026-12-31."
                    } else {
                        busy = true; msg = ""
                        scope.launch {
                            val body = JSONObject().put("code", code.trim()).put("label", label.trim())
                                .put("valid_from", dates.first ?: JSONObject.NULL)
                                .put("valid_until", dates.second ?: JSONObject.NULL)
                            when (val r = PiClient.api(c, "POST", "/allowed", body)) {
                                is Res.Ok -> { adding = false; code = ""; label = ""; from = ""; until = ""; msg = "Added."; tick++ }
                                is Res.Err -> msg = errLine(r)
                            }
                            busy = false
                        }
                    }
                }
                if (msg.isNotEmpty()) { Gap(12); Warn(msg) }
            }
        } else {
            Page("Allowed list", onBack) {
                val p = LocalPal.current
                if (mode == "age") {
                    Card { Note("The terminal is checking age, so this list is not used. Switch the rule to Allowed list in Settings to use it.") }
                    Gap(12)
                }
                Btn("ADD ID", filled = true) { msg = ""; adding = true }
                Gap(10)
                Btn(if (busy) "IMPORTING" else "IMPORT CSV", enabled = !busy) { onPick(); picker.launch("*/*") }
                Gap(6)
                Note("CSV rows: code, label, valid from, valid until. The first two are enough.")
                Gap(12)
                if (msg.isNotEmpty()) { Warn(msg); Gap(12) }
                if (err.isNotEmpty()) { Warn(err); Gap(12) }
                val l = items
                Lbl("$count entries")
                Gap(8)
                if (l != null && l.isEmpty()) {
                    Card {
                        T("LIST IS EMPTY", 24.sp, p.text, Heavy)
                        Gap(6)
                        Note("Add an ID or import a CSV file.")
                    }
                } else if (l != null) {
                    Rule()
                    for (j in l) {
                        val name = j.optString("label").ifBlank { "No label" }
                        val vf = if (j.isNull("valid_from")) 0L else j.optLong("valid_from")
                        val vu = if (j.isNull("valid_until")) 0L else j.optLong("valid_until")
                        val valid = (if (vf > 0) "from ${fmtDay(vf)} " else "") + (if (vu > 0) "until ${fmtDay(vu)}" else "")
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                                T(name, 16.sp, p.text)
                                T("Added ${fmtDay(j.optLong("added"))}" + if (valid.isNotBlank()) "  $valid" else "", 12.sp, p.sub, tnum = true)
                            }
                            SmallBtn("×", "Remove $name") { removing = j }
                        }
                        Rule()
                    }
                    if (l.size < count) {
                        Gap(12)
                        Note("Showing ${l.size} of $count entries.")
                        Gap(8)
                        Btn(if (more) "LOADING" else "LOAD MORE", enabled = !more) {
                            more = true
                            scope.launch {
                                when (val r = PiClient.api(c, "GET", "/allowed?limit=200&offset=${l.size}")) {
                                    is Res.Ok -> { items = l + objs(r.j.optJSONArray("items")); count = r.j.optInt("count", count); err = "" }
                                    is Res.Err -> err = errLine(r)
                                }
                                more = false
                            }
                        }
                    }
                }
            }
        }
        val rm = removing
        if (rm != null) {
            val name = rm.optString("label").ifBlank { "this entry" }
            Confirm("Remove ID", "Remove $name from the allowed list? That person will be rejected at the door.", "REMOVE",
                onYes = {
                    removing = null
                    scope.launch {
                        when (val r = PiClient.api(c, "POST", "/allowed/remove", JSONObject().put("id", rm.optString("id")))) {
                            is Res.Ok -> { msg = "Removed."; tick++ }
                            is Res.Err -> msg = errLine(r)
                        }
                    }
                },
                onNo = { removing = null })
        }
    }
}

// ---------------------------------------------------------------- Phones

@Composable
fun PhonesScreen(c: Creds, onForgotSelf: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<JSONObject>?>(null) }
    var err by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    var target by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(tick) {
        when (val r = PiClient.api(c, "GET", "/phones")) {
            is Res.Ok -> { items = objs(r.j.optJSONArray("phones")); err = "" }
            is Res.Err -> err = errLine(r)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Page("Phones", onBack) {
            val p = LocalPal.current
            if (err.isNotEmpty()) { Warn(err); Gap(12) }
            val l = items
            if (l != null && l.isEmpty()) {
                Card { T("NO PHONES", 24.sp, p.text, Heavy); Gap(6); Note("Paired phones appear here.") }
            } else if (l != null) {
                Rule()
                for (j in l) {
                    val revoked = j.optBoolean("revoked")
                    val cur = j.optBoolean("current")
                    val name = j.optString("name")
                    val last = if (j.isNull("last_seen")) 0L else j.optLong("last_seen")
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                            T(name + if (cur) " (this phone)" else "", 16.sp, p.text)
                            T((if (revoked) "REMOVED" else j.optString("role").uppercase()) + "  Last seen " + fmtTime(last), 12.sp, p.sub, tnum = true)
                        }
                        if (!revoked) SmallBtn("×", "Remove $name") { target = j }
                    }
                    Rule()
                }
            }
            Gap(16)
            Note("To pair another phone, run this on the terminal:  sudo vigil-admin pair   Add  --scanner  for a phone that can only scan.")
        }
        val t = target
        if (t != null) {
            val self = t.optBoolean("current")
            Confirm(
                "Remove phone",
                if (self) "This removes the phone you are holding. It will need a new pairing code." else "${t.optString("name")} will stop working at once.",
                "REMOVE",
                onYes = {
                    target = null
                    scope.launch {
                        when (val r = PiClient.api(c, "POST", "/phones/revoke", JSONObject().put("id", t.optString("id")))) {
                            is Res.Ok -> { if (self) onForgotSelf() else tick++ }
                            is Res.Err -> err = errLine(r)
                        }
                    }
                },
                onNo = { target = null })
        }
    }
}

// ---------------------------------------------------------------- Hardware test

@Composable
fun TestScreen(c: Creds, status: JSONObject?, onBack: () -> Unit) {
    val lockFitted = status?.optBoolean("relay", true) ?: true    // old terminals send nothing: assume a lock
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var confirmRelay by remember { mutableStateOf(false) }
    fun run(what: String) {
        scope.launch {
            busy = true; result = null
            when (val r = PiClient.api(c, "POST", "/test", JSONObject().put("what", what))) {
                is Res.Ok -> result = Pair(r.j.optBoolean("ok"), r.j.optString("detail"))
                is Res.Err -> result = Pair(false, errLine(r))
            }
            busy = false
        }
    }
    Box(Modifier.fillMaxSize()) {
        Page("Hardware test", onBack) {
            Note("Look at the terminal while you press. Each test runs once.")
            Gap(16)
            Btn("GREEN LED", enabled = !busy) { run("green") }
            Gap(10)
            Btn("RED LED", enabled = !busy) { run("red") }
            Gap(10)
            Btn("BUZZER", enabled = !busy) { run("buzzer") }
            Gap(10)
            Btn("CAMERA", enabled = !busy) { run("camera") }
            Gap(10)
            Btn(if (lockFitted) "ALL EXCEPT THE LOCK" else "ALL TESTS", enabled = !busy) { run("all") }
            if (lockFitted) {
                Gap(10)
                Btn("OPEN THE LOCK", filled = true, enabled = !busy) { confirmRelay = true }
            } else {
                Gap(10)
                Note("No lock is set up on this terminal, so there is no lock test.")
            }
            Gap(16)
            val r = result
            if (busy) Note("Testing.")
            else if (r != null) {
                Row(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive }, verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (r.first) C.allow else C.reject); Spacer(Modifier.width(10.dp))
                    T(if (r.first) r.second.ifBlank { "Done" } else "Failed: " + r.second.ifBlank { "no detail" }, 16.sp, LocalPal.current.text)
                }
            }
        }
        if (confirmRelay) {
            Confirm("Open the lock", "This switches the relay on for the unlock time. The door will unlock.", "OPEN",
                onYes = { confirmRelay = false; run("relay") }, onNo = { confirmRelay = false })
        }
    }
}

// ---------------------------------------------------------------- Settings

@Composable
fun SettingsScreen(
    c: Creds, status: JSONObject?, capture: Boolean, volume: Int,
    onRefresh: () -> Unit, onCapture: (Boolean) -> Unit, onVolume: (Int) -> Unit, onPreview: (String) -> Unit,
    onChangePin: () -> Unit, onForget: () -> Unit, onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf("age") }
    var minAge by remember { mutableStateOf(18) }
    var unlock by remember { mutableStateOf(3.0) }
    var loaded by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var forgetMsg by remember { mutableStateOf("") }
    var dup by remember { mutableStateOf(3.0) }
    var thr by remember { mutableStateOf<Double?>(null) }          // null = face match is off on this terminal
    var days by remember { mutableStateOf(90) }
    var timeMsg by remember { mutableStateOf("") }
    var timeBusy by remember { mutableStateOf(false) }
    var tDate by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) }
    var tTime by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.US).format(Date())) }
    var confirmTime by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(status != null) {
        val s = status
        if (!loaded && s != null) {
            mode = s.optString("mode", "age").let { if (it == "list") "list" else "age" }
            minAge = s.optInt("min_age", 18).coerceIn(1, 99)
            unlock = s.optDouble("unlock_seconds", 3.0).coerceIn(0.5, 30.0)
            dup = s.optDouble("dup_window", 3.0).coerceIn(0.5, 30.0)
            thr = if (s.has("match_threshold") && !s.isNull("match_threshold")) s.optDouble("match_threshold", 0.30).coerceIn(0.05, 0.95) else null
            days = s.optInt("log_retention_days", 90).coerceIn(1, 3650)
            loaded = true
        }
    }
    Box(Modifier.fillMaxSize()) {
        Page("Settings", onBack) {
            val p = LocalPal.current
            Lbl("This phone")
            Gap(8)
            Card {
                Stat("Terminal", c.url.removePrefix("https://"))
                Rule()
                Stat("Role", if (c.isAdmin) "Admin" else "Scanner")
                Rule()
                Stat("Certificate", c.fp.take(16).uppercase())
            }
            Gap(24)
            if (c.isAdmin) {
                Lbl("Door rule")
                Gap(8)
                if (!loaded) {
                    Note("Waiting for the terminal.")
                } else {
                    Seg(listOf("Age check", "Allowed list"), if (mode == "age") 0 else 1) { mode = if (it == 0) "age" else "list" }
                    Gap(12)
                    if (mode == "age") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Lbl("Minimum age"); T("$minAge", 22.sp, p.text, Heavy, tnum = true) }
                            SmallBtn("−", "Lower the minimum age", minAge > 1) { minAge-- }
                            Spacer(Modifier.width(8.dp))
                            SmallBtn("+", "Raise the minimum age", minAge < 99) { minAge++ }
                        }
                        Gap(12)
                    }
                    if (status?.optBoolean("relay", true) != false) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Lbl("Unlock time, seconds"); T(String.format(Locale.US, "%.1f", unlock), 22.sp, p.text, Heavy, tnum = true) }
                        SmallBtn("−", "Shorter unlock time", unlock > 0.5) { unlock = (unlock - 0.5).coerceAtLeast(0.5) }
                        Spacer(Modifier.width(8.dp))
                        SmallBtn("+", "Longer unlock time", unlock < 30.0) { unlock = (unlock + 0.5).coerceAtMost(30.0) }
                    }
                    }
                    Gap(12)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Lbl("Same card ignored for, seconds"); T(String.format(Locale.US, "%.1f", dup), 22.sp, p.text, Heavy, tnum = true) }
                        SmallBtn("−", "Shorter duplicate window", dup > 0.5) { dup = (dup - 0.5).coerceAtLeast(0.5) }
                        Spacer(Modifier.width(8.dp))
                        SmallBtn("+", "Longer duplicate window", dup < 30.0) { dup = (dup + 0.5).coerceAtMost(30.0) }
                    }
                    val t = thr
                    if (t != null) {
                        Gap(12)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Lbl("Face match strictness (higher = stricter)"); T(String.format(Locale.US, "%.2f", t), 22.sp, p.text, Heavy, tnum = true) }
                            SmallBtn("−", "Less strict", t > 0.05) { thr = (Math.round((t - 0.05) * 100) / 100.0).coerceAtLeast(0.05) }
                            Spacer(Modifier.width(8.dp))
                            SmallBtn("+", "More strict", t < 0.95) { thr = (Math.round((t + 0.05) * 100) / 100.0).coerceAtMost(0.95) }
                        }
                    }
                    Gap(12)
                    Lbl("Keep the scan log for")
                    Gap(8)
                    val keep = listOf(30, 90, 365)
                    Seg(listOf("30 days", "90 days", "1 year"), keep.indexOf(days)) { days = keep[it] }
                    if (days !in keep) { Gap(6); Note("Now $days days. Pick one to change it.") }
                    Gap(16)
                    Btn(if (busy) "SAVING" else "SAVE DOOR RULE", filled = true, enabled = !busy) {
                        busy = true; msg = ""
                        scope.launch {
                            val body = JSONObject().put("mode", mode).put("min_age", minAge).put("unlock_seconds", unlock)
                                .put("dup_window", dup).put("log_retention_days", days)
                            thr?.let { body.put("match_threshold", it) }
                            when (val r = PiClient.api(c, "POST", "/settings", body)) {
                                is Res.Ok -> { msg = "Saved on the terminal."; onRefresh() }
                                is Res.Err -> msg = errLine(r)
                            }
                            busy = false
                        }
                    }
                    if (msg.isNotEmpty()) { Gap(10); Warn(msg) }
                }
                Gap(24)
                Lbl("Terminal time")
                Gap(8)
                val canSet = status?.optBoolean("can_set_time", true) != false
                Card {
                    Stat("Terminal clock", fmtTime(status?.optLong("now", 0L) ?: 0L))
                    Rule()
                    Stat("This phone", fmtTime(System.currentTimeMillis() / 1000))
                }
                Gap(12)
                Field(tDate, { tDate = it }, "Date", "2026-12-31", KeyboardType.Ascii, mono = true)
                Gap(10)
                Field(tTime, { tTime = it }, "Time, 24 hour", "14:30", KeyboardType.Ascii, mono = true)
                Gap(12)
                Btn("SET TO THE TIME ABOVE", enabled = canSet && !timeBusy) {
                    val e = try { parseDateTime(tDate, tTime) } catch (ex: Exception) { null }
                    if (e == null) timeMsg = "Type the date as 2026-12-31 and the time as 14:30." else { timeMsg = ""; confirmTime = e }
                }
                Gap(10)
                Btn("USE THIS PHONE'S TIME", enabled = canSet && !timeBusy) { timeMsg = ""; confirmTime = System.currentTimeMillis() / 1000 }
                if (!canSet) {
                    Gap(6)
                    Note(if (status?.optBoolean("network_time", false) == true) "The terminal is getting its time from the internet, which takes priority. It cannot be set by hand while that works."
                         else "This terminal cannot set its own time. Run install.sh on it again.")
                }
                if (timeMsg.isNotEmpty()) { Gap(10); Warn(timeMsg) }
                Gap(24)
            }
            Lbl("Sound volume")
            Gap(8)
            Seg(listOf("Quiet", "Normal", "Loud"), volume) { onVolume(it); onPreview("allowed") }
            Gap(24)
            Lbl("Capture mode")
            Gap(8)
            Seg(listOf("Off", "On"), if (capture) 1 else 0) { onCapture(it == 1) }
            Gap(6)
            Note("On: scans are shown on the phone and not sent to the terminal. Use it to learn what a card contains.")
            Gap(24)
            Lbl("Security")
            Gap(8)
            Btn("CHANGE PIN", onClick = onChangePin)
            Gap(10)
            Btn("REMOVE THIS PHONE") { forgetMsg = ""; confirmForget = true }
            if (forgetMsg.isNotEmpty()) { Gap(10); Warn(forgetMsg) }
        }
        val ct = confirmTime
        if (ct != null) {
            Confirm("Set the time", "Set the terminal's clock to ${fmtFull(ct)}? Scans use this clock to check ages, so be sure it is right.", "SET TIME",
                onYes = {
                    confirmTime = null
                    scope.launch {
                        timeBusy = true; timeMsg = ""
                        when (val r = PiClient.api(c, "POST", "/time", JSONObject().put("epoch", ct))) {
                            is Res.Ok -> { timeMsg = if (r.j.optBoolean("ok")) "Terminal time set." else r.j.optString("detail", "The terminal could not set its time."); onRefresh() }
                            is Res.Err -> timeMsg = errLine(r)
                        }
                        timeBusy = false
                    }
                },
                onNo = { confirmTime = null })
        }
        if (confirmForget) {
            Confirm("Remove this phone", if (c.isAdmin) "This phone forgets the terminal and its pairing, and the terminal stops accepting it. To use it again you need a new pairing code."
                else "This phone forgets the terminal. The terminal still lists it until an admin phone removes it. To use it again you need a new pairing code.", "REMOVE",
                onYes = {
                    confirmForget = false
                    scope.launch {
                        // Tell the terminal too, so this phone's key stops working. Only admin phones may do that.
                        if (!c.isAdmin) { onForget(); return@launch }
                        when (val r = PiClient.api(c, "POST", "/phones/revoke", JSONObject().put("id", c.phoneId))) {
                            is Res.Ok -> onForget()
                            is Res.Err -> when (r.kind) {
                                // already removed or the terminal was reinstalled: nothing left to tell it
                                Why.REVOKED, Why.UNAUTH, Why.PINNED -> onForget()
                                else -> { forgetMsg = "The terminal could not be reached, so it was not told. Try again on the terminal's Wi-Fi." }
                            }
                        }
                    }
                },
                onNo = { confirmForget = false })
        }
    }
}

// ---------------------------------------------------------------- About

@Composable
fun AboutScreen(status: JSONObject?, onBack: () -> Unit) {
    Page("About", onBack) {
        val p = LocalPal.current
        T("VIGIL", 72.sp, p.text, Heavy, spacing = 6.sp)
        Gap(12)
        Card {
            Stat("App", APP_VERSION)
            Rule()
            Stat("Terminal", status?.optString("version")?.ifBlank { "unknown" } ?: "not connected")
            Rule()
            Stat("Link version", "$API")
        }
        Gap(20)
        Lbl("What this phone keeps")
        Gap(6)
        Note("The terminal address, this phone's pairing key and your PIN (as a hash). Scans and ID data are never stored on the phone.")
        Gap(16)
        Lbl("What the terminal keeps")
        Gap(6)
        Note("In age mode: the time, the result and the reason of each scan. No ID data. In list mode: a salted hash of each allowed ID. Old scans are deleted automatically.")
    }
}
