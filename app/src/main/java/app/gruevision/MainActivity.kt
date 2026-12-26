// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The only screen. It handles what needs an activity: permissions, the file picker and the volume
 * key. It passes everything else to the two view models:
 *
 * - [CameraViewModel] takes the photos.
 * - [AssistantViewModel] describes them and answers questions.
 */
class MainActivity : ComponentActivity() {

    private val app get() = application as GrueVisionApp
    private val camera: CameraViewModel by viewModels()
    private val assistant: AssistantViewModel by viewModels {
        viewModelFactory {
            initializer {
                AssistantViewModel(
                    app.model, app.modelStore, app.settings, app.createVoice(), app.phrases()
                )
            }
        }
    }

    /** Compose state, so the screen redraws when permission is granted. */
    private var cameraAllowed by mutableStateOf(false)

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            onPermissionsKnown()
        }

    private val pickModel =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { assistant.importModel(pickedFile(it)) }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC

        if (!assistant.isNoticeAccepted) {
            assistant.showNotice()
        } else if (isAllowed(Manifest.permission.CAMERA)) {
            onPermissionsKnown()
        } else if (savedInstanceState == null) {
            requestPermissions()
        }

        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val state by assistant.state.collectAsStateWithLifecycle()
                val speaking by assistant.speaking.collectAsStateWithLifecycle()
                val canSpeak by assistant.canSpeak.collectAsStateWithLifecycle()
                Screen(
                    state = state,
                    cameraAllowed = cameraAllowed,
                    busy = speaking || state.phase == Phase.THINKING,
                    canSpeak = canSpeak,
                    onReadNotice = assistant::readNotice,
                    onAcceptNotice = ::acceptNotice,
                    onPhoto = ::takePhoto,
                    onAskStart = ::startQuestion,
                    onAskEnd = assistant::finishQuestion,
                    onMore = assistant::moreDetail,
                    onRepeat = assistant::repeat,
                    onStop = assistant::interrupt,
                    onAllowCamera = ::allowCamera,
                    onChooseModel = { pickModel.launch(arrayOf("*/*")) },
                    onRetry = assistant::retryLoading,
                    onInfo = assistant::onInfoOpened,
                    onFasterAnswers = assistant::setFasterAnswers,
                    version = version,
                    cameraView = { CameraView(camera) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The user may be coming back from the phone's settings.
        if (assistant.isNoticeAccepted && !cameraAllowed && isAllowed(Manifest.permission.CAMERA)) onPermissionsKnown()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) assistant.onBackground()
    }

    // ---- Safety notice ----

    private fun acceptNotice() {
        assistant.acceptNotice()
        if (isAllowed(Manifest.permission.CAMERA)) onPermissionsKnown() else requestPermissions()
    }

    // ---- Permissions ----

    private fun isAllowed(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() =
        askPermissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))

    /** Starts the app, or explains what is missing. */
    private fun onPermissionsKnown() {
        cameraAllowed = isAllowed(Manifest.permission.CAMERA)
        if (cameraAllowed) assistant.start() else assistant.explainCamera(getString(R.string.say_need_camera))
    }

    /** Asks for the camera, or opens the settings if Android will not ask any more. */
    private fun allowCamera() {
        if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            requestPermissions()
        } else {
            // Android no longer shows the question after two refusals.
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            )
        }
    }

    // ---- Actions ----

    /** The main action, shared by touch, TalkBack and the volume key. */
    private fun takePhoto() {
        if (!cameraAllowed || !assistant.beginPhoto()) return
        camera.capture { photo ->
            if (photo != null) assistant.onPhoto(photo) else assistant.onPhotoFailed()
        }
    }

    /** Starts listening. Without permission, it says so and then asks for it. */
    private fun startQuestion() {
        val allowed = isAllowed(Manifest.permission.RECORD_AUDIO)
        assistant.startQuestion(allowed)
        if (!allowed) askPermissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
    }

    // ---- Volume down: press for a photo, hold to ask ----
    //
    // The photo is taken when the key is released, because only then is it known that it was not
    // held. While the safety notice is shown, holding the key accepts it. Volume up is left alone, so the user can always make the voice louder.

    private var askingWithKey = false
    private val showingNotice get() = assistant.state.value.phase == Phase.NOTICE
    private val usesVolumeKey get() = cameraAllowed || showingNotice

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || !usesVolumeKey) {
            return super.onKeyDown(keyCode, event)
        }
        event.startTracking()
        return true
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyLongPress(keyCode, event)
        if (showingNotice) {
            acceptNotice()
            return true
        }
        askingWithKey = true
        startQuestion()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || !usesVolumeKey) {
            return super.onKeyUp(keyCode, event)
        }
        when {
            askingWithKey -> assistant.finishQuestion()
            event.isTracking && !event.isCanceled -> takePhoto()
        }
        askingWithKey = false
        return true
    }
}

/** The live camera image. TalkBack skips it, because the touch layer above it has the label. */
@Composable
private fun CameraView(camera: CameraViewModel) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context) }
    LaunchedEffect(owner) {
        // A phone without a working camera still gets a spoken error when a photo is attempted.
        runCatching { camera.bind(owner, view.surfaceProvider) }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().clearAndSetSemantics { })
}

// Strong contrast helps people with some sight.
private val Yellow = Color(0xFFFFD600)
private val Panel = Color(0xE6000000)

/**
 * The whole screen, drawn from [state] alone.
 *
 * From back to front: the camera image, an invisible layer that takes a photo wherever it is
 * touched, at the bottom the caption and a few very large buttons, and at the top left a small
 * button that opens [InfoDialog].
 *
 * @param busy whether there is something to stop, which turns "Repeat" into "Stop".
 * @param canSpeak false if the phone has no voice. TalkBack then announces the caption.
 */
@Composable
fun Screen(
    state: UiState,
    cameraAllowed: Boolean,
    busy: Boolean,
    canSpeak: Boolean,
    onReadNotice: () -> Unit,
    onAcceptNotice: () -> Unit,
    onPhoto: () -> Unit,
    onAskStart: () -> Unit,
    onAskEnd: () -> Unit,
    onMore: () -> Unit,
    onRepeat: () -> Unit,
    onStop: () -> Unit,
    onAllowCamera: () -> Unit,
    onChooseModel: () -> Unit,
    onRetry: () -> Unit,
    onInfo: () -> Unit,
    onFasterAnswers: (Boolean) -> Unit,
    version: String,
    cameraView: @Composable () -> Unit,
) {
    if (state.phase == Phase.NOTICE) {
        NoticeScreen(onReadNotice, onAcceptNotice)
        return
    }
    val cameraLabel = stringResource(R.string.ui_camera)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black).semantics { isTraversalGroup = true }) {
        if (cameraAllowed) {
            cameraView()
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(role = Role.Button, onClick = onPhoto)
                    .semantics { contentDescription = cameraLabel }
            )
        }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
        ) {
            when {
                !cameraAllowed -> BigButton(stringResource(R.string.ui_allow_camera), onAllowCamera)
                state.phase == Phase.NEEDS_MODEL ->
                    BigButton(stringResource(R.string.ui_choose_model), onChooseModel)
                state.phase == Phase.LOAD_FAILED -> {
                    BigButton(stringResource(R.string.ui_retry), onRetry)
                    BigButton(stringResource(R.string.ui_choose_model), onChooseModel)
                }
            }
            if (state.caption.isNotEmpty()) Caption(state.caption, announce = !canSpeak, onTap = onPhoto)
            if (cameraAllowed && state.isRunning) {
                AskButton(state.phase == Phase.LISTENING, onAskStart, onAskEnd)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigButton(stringResource(R.string.ui_more), onMore, Modifier.weight(1f))
                    if (busy) {
                        BigButton(stringResource(R.string.ui_stop), onStop, Modifier.weight(1f))
                    } else {
                        BigButton(stringResource(R.string.ui_repeat), onRepeat, Modifier.weight(1f))
                    }
                }
            }
        }
        InfoButton(
            onClick = {
                showInfo = true
                onInfo()
            },
            modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp),
        )
    }
    if (showInfo) {
        InfoDialog(version, state, onFasterAnswers, onClose = { showInfo = false })
    }
}

/** The safety notice. It fills the screen, so it cannot be mistaken for a passing message. */
@Composable
private fun NoticeScreen(onRead: () -> Unit, onAccept: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(12.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(8.dp),
        ) {
            Text(
                stringResource(R.string.notice_title),
                color = Yellow,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            InfoText(stringResource(R.string.notice_text))
        }
        BigButton(stringResource(R.string.ui_repeat), onRead)
        ButtonFace(
            text = stringResource(R.string.notice_accept),
            background = Yellow,
            color = Color.Black,
            modifier = Modifier
                .heightIn(min = 120.dp)
                .clickable(role = Role.Button, onClick = onAccept),
        )
    }
}

/** Smaller than the other buttons, so that it is seldom touched instead of the camera view. */
@Composable
private fun InfoButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.ui_info)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(Panel)
            .border(2.dp, Color.White, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = label
                onClick { onClick(); true }
                // TalkBack reads the camera view and the main buttons first.
                traversalIndex = 1f
            },
    ) {
        Text("i", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * Who made the app, its licence, the switch for faster answers, and links. The links open in the
 * phone's browser. "Close" stays in view while the rest scrolls.
 */
@Composable
private fun InfoDialog(
    version: String,
    state: UiState,
    onFasterAnswers: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val browser = LocalUriHandler.current
    val github = stringResource(R.string.url_github)
    val website = stringResource(R.string.url_website)
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    // Opening a link fails on a phone without a browser, which must not close the app.
    fun open(address: String) {
        runCatching { browser.openUri(address) }
    }
    Dialog(onDismissRequest = onClose) {
        DialogPage(stringResource(R.string.info_title, version), onClose) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            ) {
                InfoText(stringResource(R.string.info_designer))
                InfoText(stringResource(R.string.info_copyright))
                InfoText(stringResource(R.string.info_license))
                InfoText(stringResource(R.string.info_disclaimer))
                FasterAnswersSwitch(state.fasterAnswers, onFasterAnswers)
                state.timing?.let { InfoText(timingText(it)) }
                BigButton(stringResource(R.string.info_github), onClick = { open(github) })
                BigButton(stringResource(R.string.info_website), onClick = { open(website) })
                BigButton(stringResource(R.string.info_libraries), onClick = { showLicenses = true })
            }
        }
    }
    if (showLicenses) LicensesDialog(onClose = { showLicenses = false })
}

/** The whole row is the switch, so it is easy to hit and TalkBack reads it as one thing. */
@Composable
private fun FasterAnswersSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Panel)
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange)
            .padding(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.info_faster),
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(stringResource(R.string.info_faster_hint), color = Color.White, fontSize = 18.sp)
        }
        Switch(
            checked = on,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedTrackColor = Yellow, checkedThumbColor = Color.Black),
        )
    }
}

@Composable
private fun timingText(timing: PhotoTiming): String {
    val processor = if (timing.onGpu) R.string.info_gpu else R.string.info_cpu
    val mode = if (timing.fasterAnswers) R.string.info_with_faster else R.string.info_without_faster
    return listOfNotNull(
        stringResource(R.string.info_first_words, timing.secondsToFirstWords),
        timing.secondsToEnd?.let { stringResource(R.string.info_end, it) },
        stringResource(R.string.info_settings, stringResource(processor), stringResource(mode)),
    ).joinToString(" ")
}

/** The libraries in the app and their licences, from a file made by the build. */
@Composable
private fun LicensesDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    // The text is thousands of paragraphs long, so it is read in the background and only the
    // visible part is drawn.
    val paragraphs by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            context.assets.open("open_source_licenses.txt").bufferedReader().use { it.readText() }
                .split(Regex("\\n\\s*\\n"))
                .map { it.replace(Regex("\\s+"), " ").trim() }
                .filter { it.isNotEmpty() }
        }
    }
    Dialog(onDismissRequest = onClose) {
        DialogPage(stringResource(R.string.info_libraries), onClose) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(paragraphs) { Text(it, color = Color.White, fontSize = 16.sp) }
            }
        }
    }
}

/** The frame shared by the popups: a title, [content], and a "Close" button that stays in view. */
@Composable
private fun DialogPage(
    title: String,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1E1E1E))
            .padding(20.dp),
    ) {
        Text(
            title,
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        content()
        ButtonFace(
            text = stringResource(R.string.ui_close),
            background = Yellow,
            color = Color.Black,
            modifier = Modifier.clickable(role = Role.Button, onClick = onClose),
        )
    }
}

@Composable
private fun InfoText(text: String) =
    Text(text, color = Color.White, fontSize = 20.sp, lineHeight = 28.sp)

/** What was last said, for people with some sight. TalkBack announces it only if speech failed. */
@Composable
private fun Caption(text: String, announce: Boolean, onTap: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    Text(
        text = text,
        color = Color.White,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Panel)
            // The text covers part of the camera view, where a touch must still take a photo.
            .pointerInput(Unit) { detectTapGestures { tap() } }
            .heightIn(max = 260.dp)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .semantics { if (announce) liveRegion = LiveRegionMode.Polite },
    )
}

/** An ordinary button in the style of this app. */
@Composable
private fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ButtonFace(
        text = text,
        background = Panel,
        color = Color.White,
        modifier = modifier.clickable(role = Role.Button, onClick = onClick),
    )
}

/**
 * Hold to talk, or tap and talk until you pause. TalkBack users double-tap, which is a tap.
 */
@Composable
private fun AskButton(listening: Boolean, onStart: () -> Unit, onEnd: () -> Unit) {
    val start by rememberUpdatedState(onStart)
    val end by rememberUpdatedState(onEnd)
    val hint = stringResource(R.string.ui_ask_hint)
    ButtonFace(
        text = stringResource(if (listening) R.string.ui_listening else R.string.ui_ask),
        background = Yellow,
        color = Color.Black,
        modifier = Modifier
            .heightIn(min = 120.dp)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        val pressedAt = System.nanoTime()
                        start()
                        tryAwaitRelease()
                        val heldMillis = (System.nanoTime() - pressedAt) / 1_000_000
                        if (heldMillis > HOLD_MILLIS) end()
                    }
                )
            }
            .semantics {
                role = Role.Button
                contentDescription = hint
                onClick { start(); true }
            },
    )
}

/** A press shorter than this is a tap, and listening goes on until the user pauses. */
private const val HOLD_MILLIS = 500

/** The look shared by all buttons: large, high contrast, and tall enough to find by touch. */
@Composable
private fun ButtonFace(text: String, background: Color, color: Color, modifier: Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .then(modifier)
            .heightIn(min = 88.dp)
            .padding(12.dp),
    ) {
        Text(text, color = color, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}
