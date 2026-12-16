package com.claudeauto.core

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small log of what happened with the car's microphone, speed sensor and dictation, kept on the
 * phone (Android/data/com.claudeauto/files/car_diag.txt) so a failed drive can be diagnosed later.
 * It never contains what was said, only sources, states and error codes.
 */
object CarDiag {
    private const val MAX_LINES = 300
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    private val _speed = MutableStateFlow("not started")
    /** Human-readable state of the car speed sensor. */
    val speed: StateFlow<String> = _speed
    private val _mic = MutableStateFlow("no dictation yet")
    /** Human-readable result of the last dictation. */
    val mic: StateFlow<String> = _mic
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    fun init(context: Context) {
        val f = File(context.getExternalFilesDir(null) ?: context.filesDir, "car_diag.txt")
        file = f
        runCatching { if (f.exists()) f.readLines().takeLast(MAX_LINES).forEach { lines.addLast(it) } }
        _log.value = lines.toList()
    }

    @Synchronized fun note(tag: String, msg: String) {
        Log.i("CarDiag", "$tag: $msg")
        val line = "${fmt.format(Date())} [$tag] $msg"
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        _log.value = lines.toList()
        runCatching { file?.writeText(lines.joinToString("\n") + "\n") }
    }

    fun speedState(s: String) { if (_speed.value != s) { _speed.value = s; note("speed", s) } }
    fun micState(s: String) { _mic.value = s; note("mic", s) }
}
