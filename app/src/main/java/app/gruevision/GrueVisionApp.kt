package app.gruevision

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.Locale

/** Creates the long-lived parts of the app. */
class GrueVisionApp : Application() {

    /** One per process, and never closed: Android frees the memory when the process ends. */
    val model: SceneModel by lazy {
        VlmEngine(
            workDir = File(noBackupFilesDir, "litert"),
            prompts = prompts(),
            appVersion = packageManager.getPackageInfo(packageName, 0).longVersionCode.toString(),
        )
    }

    val modelStore: ModelStore by lazy {
        ModelStore(listOfNotNull(File(noBackupFilesDir, "models"), getExternalFilesDir(null)))
    }

    fun createVoice(): Voice =
        TtsSttManager(this, Locale.forLanguageTag(getString(R.string.speech_locale)))
}

private fun Context.prompts() = Prompts(
    system = getString(R.string.prompt_system),
    describe = getString(R.string.prompt_describe),
    detail = getString(R.string.prompt_detail),
    question = { getString(R.string.prompt_question, it) },
)

fun Context.phrases() = Phrases(
    safety = getString(R.string.say_safety),
    loading = getString(R.string.say_loading),
    ready = getString(R.string.say_ready),
    stillLoading = getString(R.string.say_still_loading),
    looking = getString(R.string.say_looking),
    checking = getString(R.string.say_checking),
    noPhoto = getString(R.string.say_no_photo),
    tooDark = getString(R.string.say_too_dark),
    captureFailed = getString(R.string.say_capture_failed),
    nothingHeard = getString(R.string.say_nothing_heard),
    micMissing = getString(R.string.say_mic_missing),
    speechUnavailable = getString(R.string.say_speech_unavailable),
    speechLanguage = getString(R.string.say_speech_language),
    answerFailed = getString(R.string.say_answer_failed),
    emptyAnswer = getString(R.string.say_empty_answer),
    loadFailed = getString(R.string.say_load_failed),
    needModel = getString(R.string.say_need_model),
    importing = getString(R.string.say_importing),
    importProgress = { getString(R.string.say_import_progress, it) },
    importFailed = getString(R.string.say_import_failed),
    importNoSpace = getString(R.string.say_import_no_space),
    importWrongFile = getString(R.string.say_import_wrong_file),
)

/** Describes a document chosen in Android's file picker. */
fun Context.pickedFile(uri: Uri): PickedFile {
    var name = uri.lastPathSegment.orEmpty()
    var size: Long? = null
    contentResolver.query(uri, null, null, null, null)?.use { row ->
        if (row.moveToFirst()) {
            val nameColumn = row.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeColumn = row.getColumnIndex(OpenableColumns.SIZE)
            if (nameColumn >= 0) name = row.getString(nameColumn)
            if (sizeColumn >= 0 && !row.isNull(sizeColumn)) size = row.getLong(sizeColumn)
        }
    }
    return PickedFile(name, size) {
        contentResolver.openInputStream(uri) ?: throw IOException("Cannot open $uri")
    }
}
