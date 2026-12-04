package com.vigil.scanner

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class Dest { SCAN, PAIR, PIN, ADMIN, SCANS, ALLOWED, PHONES, TEST, SETTINGS, ABOUT }
enum class Kind { ALLOWED, REJECTED, DOWN, DUP }
enum class Problem { REVOKED, CLOCK, VERSION, CERT }

sealed interface UI {
    data object Scanning : UI
    data class Raw(val s: Scan) : UI
    data class Result(val kind: Kind, val reason: String) : UI
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { App(this) }
    }
}

fun normalizeUrl(raw: String): String? {
    var s = raw.trim().trimEnd('/')
    if (s.isEmpty() || s.startsWith("http://")) return null
    if (!s.startsWith("https://")) s = "https://$s"
    val host = s.removePrefix("https://")
    if (host.isEmpty() || host.contains('/') || host.contains(' ')) return null
    if (!host.contains(':')) s = "$s:8443"
    return s
}

@Composable
fun App(act: MainActivity) {
    val prefs = remember { Prefs(act) }
    var creds by remember { mutableStateOf(prefs.creds()) }
    var capture by remember { mutableStateOf(prefs.capture) }
    val stack = remember { mutableStateListOf(if (prefs.creds() == null && !prefs.capture) Dest.PAIR else Dest.SCAN) }
    val dest = stack.last()
    var pinChange by remember { mutableStateOf(false) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(act, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var ui by remember { mutableStateOf<UI>(UI.Scanning) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Problem?>(null) }
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var linkUp by remember { mutableStateOf<Boolean?>(null) }
    var pollTick by remember { mutableStateOf(0) }
    var lastText by remember { mutableStateOf("") }
    var lastSeen by remember { mutableStateOf(0L) }
    var volume by remember { mutableStateOf(prefs.volume) }
    val keepUnlocked = remember { booleanArrayOf(false) }
    val scope = rememberCoroutineScope()
    val fb = remember { Feedback(act, prefs.volume) }
    DisposableEffect(Unit) { onDispose { fb.release() } }

    fun push(d: Dest) { if (stack.last() != d) stack.add(d) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun reset(d: Dest) { stack.add(d); val n = stack.size - 1; repeat(n) { stack.removeAt(0) } }
    fun forget() {
        prefs.clearCreds(); creds = null; problem = null; status = null; linkUp = null; ui = UI.Scanning
        reset(Dest.PAIR)
    }

    // light status-bar icons on dark screens, dark icons on the light admin screens
    val darkTheme = isSystemInDarkTheme()
    val view = LocalView.current
    SideEffect {
        val light = !darkTheme && (dest != Dest.SCAN || problem != null)
        val ctl = WindowCompat.getInsetsController(act.window, view)
        ctl.isAppearanceLightStatusBars = light
        ctl.isAppearanceLightNavigationBars = light
    }

    // leaving the app locks the admin area again
    DisposableEffect(Unit) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) keepUnlocked[0] = false
            if (e == Lifecycle.Event.ON_STOP && !keepUnlocked[0]) {
                if (stack.any { it != Dest.SCAN && it != Dest.PAIR }) reset(if (creds == null && !capture) Dest.PAIR else Dest.SCAN)
            }
        }
        act.lifecycle.addObserver(o)
        onDispose { act.lifecycle.removeObserver(o) }
    }

    LaunchedEffect(Unit) { if (!granted && stack.last() == Dest.SCAN) ask.launch(Manifest.permission.CAMERA) }

    // terminal health, every 5 seconds while paired
    LaunchedEffect(creds, pollTick) {
        val c = creds
        if (c == null) { status = null; linkUp = null } else {
            while (true) {
                when (val r = withContext(Dispatchers.IO) { PiClient.call(c, "GET", "/status", null, 3000) }) {
                    is Res.Ok -> {
                        linkUp = true; status = r.j
                        if (r.j.optInt("api", -1) != API) problem = Problem.VERSION
                        else if (problem == Problem.VERSION || problem == Problem.CLOCK) problem = null
                    }
                    is Res.Err -> when (r.kind) {
                        Why.REVOKED, Why.UNAUTH -> { linkUp = true; problem = Problem.REVOKED }
                        Why.CLOCK -> { linkUp = true; problem = Problem.CLOCK }
                        Why.PINNED -> { linkUp = false; problem = Problem.CERT }
                        else -> linkUp = false
                    }
                }
                delay(5000)
            }
        }
    }
    LaunchedEffect(ui) { if (ui is UI.Result) { delay(1500); ui = UI.Scanning } }

    fun onScan(s: Scan) {
        val now = System.currentTimeMillis()
        // holding the same card in view must not fire again; it has to leave the frame first
        if (s.text == lastText && now - lastSeen < 2500) { lastSeen = now; return }
        if (busy || ui !is UI.Scanning || problem != null || dest != Dest.SCAN) return
        lastText = s.text; lastSeen = now
        val c = creds
        if (c == null || capture) { fb.tick(); ui = UI.Raw(s); return }
        busy = true
        scope.launch {
            try {
                when (val a = withContext(Dispatchers.IO) { PiClient.scan(c, s.text) }) {
                    is Answer.Ok -> if (a.allowed) { fb.allowed(); ui = UI.Result(Kind.ALLOWED, a.reason) }
                                    else { fb.rejected(); ui = UI.Result(Kind.REJECTED, a.reason) }
                    Answer.Ignored -> { fb.tick(); ui = UI.Result(Kind.DUP, "Same card was just scanned") }
                    is Answer.Down -> { fb.error(); ui = UI.Result(Kind.DOWN, a.why) }
                    is Answer.Problem -> {
                        fb.error()
                        problem = when (a.why) { Why.CLOCK -> Problem.CLOCK; Why.PINNED -> Problem.CERT; else -> Problem.REVOKED }
                    }
                }
            } finally { busy = false }
        }
    }

    fun openMenu() {
        if (creds == null) push(Dest.PAIR) else { pinChange = false; push(Dest.PIN) }
    }

    BackHandler(enabled = stack.size > 1) { pop() }
    BackHandler(enabled = dest == Dest.SCAN && ui !is UI.Scanning) { ui = UI.Scanning }

    Box(Modifier.fillMaxSize().background(C.s950)) {
        val c = creds
        when (dest) {
            Dest.SCAN -> {
                if (!granted) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().padding(32.dp), Arrangement.Center) {
                        T("CAMERA NEEDED", 40.sp, C.s100, Heavy)
                        T("Vigil needs the camera to read IDs. Nothing is saved or sent anywhere except to your terminal.",
                            16.sp, C.s400, modifier = Modifier.padding(vertical = 16.dp))
                        Btn("ALLOW CAMERA", filled = true) { ask.launch(Manifest.permission.CAMERA) }
                        T("If nothing happens, open Android Settings, Apps, Vigil, Permissions and allow the camera.", 14.sp, C.s400,
                            modifier = Modifier.padding(top = 16.dp))
                    }
                } else {
                    val clockBad = status?.optBoolean("clock_ok", true) == false
                    ScanScreen(
                        status = when {
                            c == null || capture -> "Capture mode, no terminal"
                            linkUp == false -> "Terminal not reachable"
                            linkUp == null -> "Checking terminal"
                            clockBad -> "Terminal clock wrong"
                            else -> "Terminal connected"
                        },
                        warn = c != null && !capture && (linkUp == false || clockBad),
                        onScan = ::onScan,
                        onMenu = ::openMenu,
                    )
                    when (val u = ui) {
                        is UI.Result -> ResultScreen(u)
                        is UI.Raw -> RawScreen(u.s, act) { ui = UI.Scanning }
                        UI.Scanning -> {}
                    }
                }
            }
            Dest.PAIR -> PairScreen(
                prefs = prefs,
                onBack = if (stack.size > 1) ({ pop() }) else null,
                onPaired = { nc -> creds = nc; capture = false; prefs.capture = false; problem = null; ui = UI.Scanning; reset(Dest.SCAN) },
                onCapture = { capture = true; prefs.capture = true; reset(Dest.SCAN) },
            )
            Dest.PIN -> PinScreen(
                prefs = prefs, setMode = pinChange || !prefs.hasPin(),
                onBack = { pop() },
                onDone = { if (pinChange) { pinChange = false; pop() } else { stack[stack.lastIndex] = Dest.ADMIN } },
            )
            else -> if (c == null) {
                LaunchedEffect(Unit) { reset(Dest.PAIR) }
            } else when (dest) {
                Dest.ADMIN -> AdminHome(c, status, linkUp, { pollTick++ }, ::push, { pop() })
                Dest.SCANS -> ScansScreen(c) { pop() }
                Dest.ALLOWED -> AllowedScreen(c, status?.optString("mode", "") ?: "", { keepUnlocked[0] = true }) { pop() }
                Dest.PHONES -> PhonesScreen(c, onForgotSelf = { forget() }) { pop() }
                Dest.TEST -> TestScreen(c) { pop() }
                Dest.SETTINGS -> SettingsScreen(
                    c, status, capture, volume,
                    onRefresh = { pollTick++ },
                    onCapture = { capture = it; prefs.capture = it },
                    onVolume = { volume = it; prefs.volume = it; fb.setVolume(it) },
                    onPreview = { fb.preview(it) },
                    onChangePin = { pinChange = true; push(Dest.PIN) },
                    onForget = { forget() },
                    onBack = { pop() },
                )
                Dest.ABOUT -> AboutScreen(status) { pop() }
                else -> {}
            }
        }
        val pr = problem
        if (pr != null && dest != Dest.PAIR) {
            ProblemScreen(
                pr,
                onRetry = { problem = null; pollTick++ },
                onPairAgain = { forget() },
            )
        }
    }
}

@Composable
fun ResultScreen(r: UI.Result) {
    val (bg, word) = when (r.kind) {
        Kind.ALLOWED -> C.allow to "ALLOWED"
        Kind.REJECTED -> C.reject to "REJECTED"
        Kind.DOWN -> C.caution to "NO ANSWER"
        Kind.DUP -> C.s700 to "ALREADY SCANNED"
    }
    val fg = if (r.kind == Kind.DOWN) C.s950 else Color.White
    Column(
        Modifier.fillMaxSize().pointerInput(Unit) {}.background(bg).systemBarsPadding().padding(24.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        T(word, 76.sp, fg, Heavy, align = TextAlign.Center)
        T(r.reason, 20.sp, fg, align = TextAlign.Center, modifier = Modifier.padding(top = 12.dp))
    }
}

/** Capture mode: shows exactly what the camera read. Used to learn a card's format. */
@Composable
fun RawScreen(s: Scan, ctx: Context, done: () -> Unit) {
    Column(Modifier.fillMaxSize().background(C.s950).systemBarsPadding().padding(24.dp)) {
        T(s.kind, 40.sp, C.s100, Heavy)
        T("This is personal data. Do not share a real person's card.", 13.sp, C.caution,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        Column(Modifier.weight(1f).fillMaxWidth().border(1.dp, C.s700).background(C.s900)
            .verticalScroll(rememberScrollState()).padding(12.dp)) {
            T(s.text.replace("\u001e", "<RS>").replace("\r", "<CR>").replace("\u0000", "<NUL>"), 13.sp, C.s100, Mono)
        }
        Gap(12)
        Btn("COPY") {
            try {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("scan", s.text))
            } catch (e: Exception) { }
        }
        Gap(10)
        Btn("SCAN AGAIN", filled = true, onClick = done)
    }
}

@Composable
fun ProblemScreen(p: Problem, onRetry: () -> Unit, onPairAgain: () -> Unit) {
    val pal = palNow()
    val (title, line) = when (p) {
        Problem.REVOKED -> "Phone removed" to "This phone was removed from the terminal. Pair it again to keep scanning."
        Problem.CLOCK -> "Clocks differ" to "The phone and the terminal disagree about the time. Set this phone's time to automatic. If it already is, the terminal's clock is wrong."
        Problem.VERSION -> "Version mismatch" to "This app (version $APP_VERSION) and the terminal software do not match. Update the older one. Scanning is paused so nothing misfires."
        Problem.CERT -> "Terminal changed" to "The terminal's security certificate is not the one this phone paired with. If you reinstalled the terminal software, pair again. If you did not, do not scan."
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalPal provides pal) {
        Column(
            Modifier.fillMaxSize().pointerInput(Unit) {}.background(pal.bg).systemBarsPadding().padding(28.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
            Arrangement.Center,
        ) {
            T(title.uppercase(), 44.sp, pal.text, Heavy)
            T(line, 17.sp, pal.sub, modifier = Modifier.padding(top = 12.dp, bottom = 28.dp))
        }
        Column(Modifier.fillMaxSize().pointerInput(Unit) {}.systemBarsPadding().padding(28.dp), Arrangement.Bottom) {
            if (p == Problem.REVOKED || p == Problem.CERT) {
                Btn("PAIR AGAIN", filled = true, onClick = onPairAgain)
            } else {
                Btn("TRY AGAIN", filled = true, onClick = onRetry)
            }
        }
    }
}

@Composable
fun PairScreen(prefs: Prefs, onBack: (() -> Unit)?, onPaired: (Creds) -> Unit, onCapture: () -> Unit) {
    var addr by remember { mutableStateOf(prefs.lastUrl.ifBlank { "https://" }) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Page("Pair", onBack) {
        T("VIGIL", 56.sp, LocalPalText(), Heavy, spacing = 4.sp)
        Gap(8)
        Note("Pair this phone with the terminal once. On the terminal run:  sudo vigil-admin pair  and type the 6 digit code here within 5 minutes.")
        Gap(20)
        Field(addr, { addr = it }, "Terminal address", "https://192.168.1.50", KeyboardType.Uri, mono = true)
        Gap(16)
        Field(code, { code = it.filter { ch -> ch.isDigit() }.take(6) }, "Pairing code", "6 digits", KeyboardType.Number, mono = true)
        Gap(20)
        Btn(if (busy) "PAIRING" else "PAIR", filled = true, enabled = !busy) {
            val url = normalizeUrl(addr)
            if (url == null) {
                msg = "Enter the terminal address, starting with https://"
            } else if (code.length != 6) {
                msg = "The code has 6 digits."
            } else {
                run {
                    busy = true; msg = ""
                    scope.launch {
                        val name = Build.MODEL.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.take(40).ifBlank { "Phone" }
                        val r = withContext(Dispatchers.IO) { PiClient.pair(url, code, name) }
                        busy = false
                        when (r) {
                            is Res.Ok -> {
                                val j = r.j
                                val id = j.optString("phone_id"); val tok = j.optString("token")
                                val fp = j.optString("fp"); val role = j.optString("role")
                                if (j.optInt("api", -1) != API) msg = "Version mismatch. The terminal and this app need the same version."
                                else if (id.isBlank() || tok.isBlank() || fp.isBlank() || role.isBlank()) msg = "The terminal gave an unexpected answer."
                                else {
                                    val c = Creds(url, id, tok, fp, role)
                                    prefs.saveCreds(c); prefs.lastUrl = url
                                    onPaired(c)
                                }
                            }
                            is Res.Err -> msg = when (r.kind) {
                                Why.UNREACHABLE -> "Terminal not reachable. Check the address and that this phone is on the same Wi-Fi."
                                Why.BADCODE -> "Wrong or expired code. Run sudo vigil-admin pair on the terminal for a new one."
                                Why.RATE -> "Too many tries. Wait ${r.retry} seconds."
                                else -> r.msg
                            }
                        }
                    }
                }
            }
        }
        if (msg.isNotEmpty()) {
            Gap(12)
            T(msg, 15.sp, LocalPalText(), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
        }
        Gap(28)
        Lbl("No terminal yet?")
        Gap(8)
        Btn("USE CAPTURE MODE", onClick = onCapture)
        Gap(8)
        Note("Capture mode shows exactly what the camera reads. Use it to learn a card's format.")
    }
}

@Composable
fun LocalPalText(): Color = LocalPal.current.text
