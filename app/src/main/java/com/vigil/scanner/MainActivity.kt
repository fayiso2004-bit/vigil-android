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
enum class FaceKind { MATCH, MISMATCH, UNKNOWN }

sealed interface UI {
    data object Scanning : UI
    data class Raw(val s: Scan) : UI
    data class Result(val kind: Kind, val reason: String) : UI
    /** After the back scan is accepted, when the terminal has face match on: waiting for a picture of the card's photo side.
     *  The verdict is held back until this step is done, so the person gets one calm answer at the end. */
    data object Face : UI
    data class FaceDone(val kind: FaceKind, val detail: String) : UI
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
    var faceReason by remember { mutableStateOf("") }      // the terminal's allowed reason, shown as the verdict after the face step
    var faceBusy by remember { mutableStateOf(false) }
    var faceLast by remember { mutableStateOf("") }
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
    // leaving the face check: the same card must leave the frame before it can be scanned again
    fun endFace() { lastSeen = System.currentTimeMillis(); ui = UI.Scanning }
    // The terminal holds an allowed card (no green light, no buzzer) until it hears how the face step ended.
    // how: match | skipped | override. Allowed shows the green verdict only after the terminal confirmed it.
    var verdictBusy by remember { mutableStateOf(false) }
    suspend fun finish(allow: Boolean, how: String) {
        if (verdictBusy) return
        verdictBusy = true
        try {
            val c = creds
            val r = if (c == null) null else withContext(Dispatchers.IO) { PiClient.verdict(c, allow, how) }
            if (!allow) { endFace(); return }
            if (r is Res.Ok && r.j.optString("result") == "allowed") {
                fb.allowed(); ui = UI.FaceDone(FaceKind.MATCH, faceReason)
            } else {
                fb.error(); ui = UI.Result(Kind.DOWN, "No confirmation from the terminal. Check the terminal, then scan the card again if it did not open.")
            }
        } finally { verdictBusy = false }
    }
    fun skipFace() { scope.launch { finish(true, "skipped") } }          // no face check, staff chose to go on
    fun overrideFace() { scope.launch { finish(true, "override") } }     // face did not match, staff allow anyway
    fun refuseFace() { scope.launch { finish(false, "match") } }         // staff do not allow

    LaunchedEffect(ui) {
        when (val u = ui) {
            is UI.Result -> {
                delay(1500)
                ui = UI.Scanning
            }
            UI.Face -> {
                delay(12000)                     // no usable picture in time: tell staff to check by eye
                if (ui is UI.Face) ui = UI.FaceDone(FaceKind.UNKNOWN, faceLast.ifBlank { "No photo seen on the card." })
            }
            is UI.FaceDone -> {
                if (u.kind == FaceKind.MATCH) { delay(1500); endFace() }
            }
            else -> {}
        }
    }

    // face check: a picture of the card's photo side goes to the terminal, which compares it with the face at its camera.
    // The face result never rejects by itself: a match sends "allowed", anything else waits for staff (ALLOW ANYWAY / DO NOT ALLOW).
    suspend fun applyFace(a: FaceAnswer) {
        if (ui !is UI.Face) return                    // skipped or timed out while the terminal was thinking
        when (a) {
            is FaceAnswer.Verdict -> {
                if (a.verdict == "match") {
                    finish(true, "match")
                } else if (a.verdict == "mismatch") {
                    fb.rejected()
                    val s = a.score; val n = a.needs
                    val detail = if (s != null && n != null) String.format(java.util.Locale.US, "Match score %.2f, needs %.2f", s, n) else ""
                    ui = UI.FaceDone(FaceKind.MISMATCH, detail)
                } else if (!a.retry) {
                    fb.error(); ui = UI.FaceDone(FaceKind.UNKNOWN, a.reason)
                } else {
                    faceLast = a.reason                  // keep trying until the timer runs out
                }
            }
            is FaceAnswer.Down -> { fb.error(); ui = UI.FaceDone(FaceKind.UNKNOWN, a.why) }
            is FaceAnswer.Problem -> {
                fb.error()
                problem = when (a.why) { Why.CLOCK -> Problem.CLOCK; Why.PINNED -> Problem.CERT; else -> Problem.REVOKED }
                ui = UI.Scanning
            }
        }
    }

    fun onPhoto(b: ByteArray) {
        val c = creds ?: return
        if (ui !is UI.Face || faceBusy) return
        faceBusy = true
        scope.launch {
            try {
                val a = withContext(Dispatchers.IO) { PiClient.face(c, b) }
                applyFace(a)
            } finally { faceBusy = false }
        }
    }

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
                    is Answer.Ok -> if (a.allowed) {
                        if (a.faceCheck) {     // the terminal itself says it is holding this card for the face step
                            // only allowed people get a face check, and they get the verdict after it, not before
                            fb.scanned(); faceReason = a.reason; faceLast = ""; ui = UI.Face
                        } else { fb.allowed(); ui = UI.Result(Kind.ALLOWED, a.reason) }
                    }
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
    BackHandler(enabled = dest == Dest.SCAN && ui !is UI.Scanning) {
        val u = ui          // Back never allows anyone: during the face step or an amber screen it means "do not allow"
        if (u is UI.Face || (u is UI.FaceDone && u.kind != FaceKind.MATCH)) refuseFace() else endFace()
    }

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
                    val logBad = status?.optBoolean("log_ok", true) == false
                    ScanScreen(
                        status = when {
                            c == null || capture -> "Capture mode, no terminal"
                            linkUp == false -> "Terminal not reachable"
                            linkUp == null -> "Checking terminal"
                            clockBad -> "Terminal clock wrong"
                            logBad -> "Terminal cannot save its scan log"
                            else -> "Terminal connected"
                        },
                        warn = c != null && !capture && (linkUp == false || clockBad || logBad),
                        onScan = ::onScan,
                        onMenu = ::openMenu,
                        photoMode = ui is UI.Face,
                        onPhoto = ::onPhoto,
                    )
                    when (val u = ui) {
                        is UI.Result -> ResultScreen(u)
                        is UI.Raw -> RawScreen(u.s, act) { ui = UI.Scanning }
                        UI.Face -> FaceStepScreen(faceLast) { skipFace() }
                        is UI.FaceDone -> FaceDoneScreen(u, onOk = { if (u.kind == FaceKind.MATCH) endFace() else refuseFace() },
                            onOverride = { overrideFace() })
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
                Dest.TEST -> TestScreen(c, status) { pop() }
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
                onFixClock = if (c?.isAdmin == true) ({
                    scope.launch {
                        val cc = creds
                        if (cc != null) {
                            withContext(Dispatchers.IO) { PiClient.call(cc, "POST", "/time", JSONObject().put("epoch", System.currentTimeMillis() / 1000), 8000) }
                            problem = null; pollTick++
                        }
                    }
                }) else null,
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

/** Face check prompt. A strip at the bottom so the camera stays visible. SKIP gives the allowed verdict without a face check. */
@Composable
fun FaceStepScreen(last: String, onSkip: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xE6141516))
                .systemBarsPadding().padding(24.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            T("FACE CHECK", 32.sp, C.s100, Heavy)
            T("Turn the card over and hold the PHOTO side in the frame. The person looks at the terminal camera.",
                16.sp, C.s100, modifier = Modifier.padding(top = 8.dp))
            if (last.isNotBlank()) T(last, 14.sp, C.caution, modifier = Modifier.padding(top = 8.dp))
            Gap(16)
            Btn("SKIP", onClick = onSkip)
        }
    }
}

/** Face check result. Only a match goes away by itself: a mismatch or an unclear result waits for staff. */
@Composable
fun FaceDoneScreen(r: UI.FaceDone, onOk: () -> Unit, onOverride: () -> Unit = {}) {
    val (bg, word, line) = when (r.kind) {
        FaceKind.MATCH -> Triple(C.allow, "ALLOWED", r.detail)       // the one verdict, shown after the face step
        FaceKind.MISMATCH -> Triple(C.caution, "FACE DOES NOT MATCH", "Check the ID by eye before letting this person in.")
        FaceKind.UNKNOWN -> Triple(C.caution, "COULD NOT COMPARE", "Check the ID by eye.")
    }
    val fg = if (r.kind == FaceKind.MATCH) Color.White else C.s950
    Column(
        Modifier.fillMaxSize().pointerInput(Unit) {}.background(bg).systemBarsPadding().padding(24.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        T(word, if (r.kind == FaceKind.MATCH) 76.sp else 48.sp, fg, Heavy, align = TextAlign.Center)
        if (line.isNotEmpty()) T(line, 20.sp, fg, align = TextAlign.Center, modifier = Modifier.padding(top = 12.dp))
        if (r.kind != FaceKind.MATCH && r.detail.isNotBlank()) T(r.detail, 14.sp, fg, align = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        if (r.kind != FaceKind.MATCH) {
            // the receptionist decides: a new haircut, glasses or an old photo can fail the match
            Gap(24); Btn("ALLOW ANYWAY", filled = true, onClick = onOverride)
            Gap(10); Btn("DO NOT ALLOW", onClick = onOk)
        }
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
fun ProblemScreen(p: Problem, onRetry: () -> Unit, onPairAgain: () -> Unit, onFixClock: (() -> Unit)? = null) {
    val pal = palNow()
    val (title, line) = when (p) {
        Problem.REVOKED -> "Phone removed" to "This phone was removed from the terminal. Pair it again to keep scanning."
        Problem.CLOCK -> "Clocks differ" to "The phone and the terminal disagree about the time. Set this phone's time to automatic. If it already is, the terminal's clock is wrong: on an admin phone you can set the terminal to this phone's time below."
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
                if (p == Problem.CLOCK && onFixClock != null) {      // admin phones can put the terminal right from here
                    Btn("SET TERMINAL TO THIS PHONE'S TIME", onClick = onFixClock)
                    Gap(10)
                }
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
                                Why.UNREACHABLE -> "${r.msg.ifBlank { "Terminal not reachable" }}. Check the address and that this phone is on the same Wi-Fi."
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
