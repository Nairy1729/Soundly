package com.soundly.audiostickers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.Build
import androidx.work.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

internal const val IMPORT_ACTION = "com.soundly.audiostickers.IMPORT_RESULT"
internal const val RETRY_ACTION = "com.soundly.audiostickers.RETRY_REEL"
private const val MAX_DOWNLOAD = 64L * 1024 * 1024
private val shortCode = Regex("[A-Za-z0-9_-]{1,32}")

internal fun canonicalReel(value: String): String? = runCatching {
    val uri = URI(value)
    val match = Regex("/(reel|reels|p)/([A-Za-z0-9_-]{1,32})/?").matchEntire(uri.rawPath)
    val valid = uri.scheme == "https" && uri.rawAuthority.lowercase(Locale.ROOT) in
        setOf("www.instagram.com", "instagram.com", "m.instagram.com")
    if (valid && match != null) {
        val route = if (match.groupValues[1] == "p") "p" else "reel"
        "https://www.instagram.com/$route/${match.groupValues[2]}/"
    } else null
}.getOrNull()

private fun usefulReelText(value: String?): String {
    val cleaned = value.orEmpty().replace(Regex("(?:#\\S+|https?://\\S+)"), "")
        .replace(Regex("\\s+"), " ").trim(' ', '-', '·', '|')
    return cleaned.takeUnless {
        Regex("(?i)^(video|reel|original audio|instagram audio)(?:\\s+by\\s+.+)?$").matches(it)
    }.orEmpty()
}

internal fun hasUsefulReelMetadata(title: String?, artist: String?, caption: String?): Boolean =
    usefulReelText(title).isNotBlank() || usefulReelText(caption).isNotBlank()

internal fun reelName(code: String, title: String?, artist: String?, caption: String?, creator: String?,
                      speech: String? = null): String {
    val track = usefulReelText(title)
    val performer = usefulReelText(artist)
    val details = usefulReelText(caption)
    val spoken = usefulReelText(speech)
    val account = usefulReelText(creator)
    val name = when {
        track.isNotBlank() -> listOf(track, performer).filter(String::isNotBlank).joinToString(" — ")
        details.isNotBlank() -> details
        spoken.isNotBlank() -> spoken
        performer.isNotBlank() -> "Audio by $performer · $code"
        account.isNotBlank() -> "$account · $code"
        else -> "Instagram Reel $code"
    }
    return name.take(80).trimEnd()
}

private suspend fun transcribeReelSpeech(context: Context, pcm: Pcm): String? {
    if (Build.VERSION.SDK_INT < 33 ||
        !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return null
    val sample = File.createTempFile("reel-speech-", ".pcm", context.cacheDir)
    var recognizer: SpeechRecognizer? = null
    var descriptor: ParcelFileDescriptor? = null
    try {
        val sampleRate = 16000
        val frameCount = minOf(pcm.frames, pcm.rate * 12L)
        val inputBytes = ByteArray((frameCount * pcm.channels * 2).toInt())
        pcm.file.inputStream().use { input ->
            var offset = 0
            while (offset < inputBytes.size) {
                val count = input.read(inputBytes, offset, inputBytes.size - offset)
                if (count < 0) break
                offset += count
            }
            if (offset < inputBytes.size) return null
        }
        val outputCount = (frameCount * sampleRate / pcm.rate).toInt()
        val output = ByteBuffer.allocate(outputCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        val input = ByteBuffer.wrap(inputBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until outputCount) {
            val frame = (index.toLong() * pcm.rate / sampleRate).toInt()
            val offset = frame * pcm.channels * 2
            var value = input.getShort(offset).toInt()
            if (pcm.channels == 2) value = (value + input.getShort(offset + 2).toInt()) / 2
            output.putShort(value.toShort())
        }
        sample.writeBytes(output.array())
        val result = kotlinx.coroutines.CompletableDeferred<String?>()
        withContext(Dispatchers.Main.immediate) {
            val activeRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = activeRecognizer
            val activeDescriptor = ParcelFileDescriptor.open(sample, ParcelFileDescriptor.MODE_READ_ONLY)
            descriptor = activeDescriptor
            fun finish(text: String?) {
                if (!result.isCompleted) result.complete(text)
                runCatching { activeDescriptor.close() }
            }
            activeRecognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: android.os.Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { finish(null) }
                override fun onResults(results: android.os.Bundle?) {
                    finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
                }
                override fun onPartialResults(partialResults: android.os.Bundle?) {}
                override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, activeDescriptor)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRate)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            activeRecognizer.startListening(intent)
        }
        return kotlinx.coroutines.withTimeoutOrNull(15000) { result.await() }?.take(80)
    } catch (_: Exception) {
        return null
    } finally {
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            runCatching { descriptor?.close() }
        }
        sample.delete()
    }
}

internal fun validBackend(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.host != null && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
        uri.rawPath in listOf("", "/") && (uri.scheme == "https" ||
        BuildConfig.DEBUG && uri.scheme == "http" && uri.host in setOf("127.0.0.1", "10.0.2.2"))
}.getOrDefault(false)

internal fun queueReel(context: Context, reel: String) {
    val code = reel.trimEnd('/').substringAfterLast('/')
    require(shortCode.matches(code))
    val request = OneTimeWorkRequestBuilder<ReelWorker>()
        .setInputData(workDataOf("reel" to reel))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, java.util.concurrent.TimeUnit.SECONDS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork("reel-$code", ExistingWorkPolicy.KEEP, request)
}

private class ReelFailure(val reason: String, val retryable: Boolean) : IOException()

class ReelWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = context.applicationContext as Verya
    private val library get() = app.repository
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val progressId get() = 0x20000000 + (id.hashCode() and 0x0FFFFFFF)
    private val resultId get() = 0x30000000 + (id.hashCode() and 0x0FFFFFFF)
    private val channel = "reel_imports"

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val reel = inputData.getString("reel")?.let(::canonicalReel) ?: return@withContext Result.failure()
        val code = reel.trimEnd('/').substringAfterLast('/')
        manager.createNotificationChannel(NotificationChannel(channel, "Reel imports", NotificationManager.IMPORTANCE_LOW))
        try {
            val previous = library.dao.reel(reel)?.takeIf { library.file(it) != null }
            if (previous != null) {
                resultNotification("Audio is already in Verya.", previous.id, reel)
                return@withContext Result.success()
            }
            val configuredBase = if (BuildConfig.DEBUG) app.preferences.getString("backend", "").orEmpty().trimEnd('/') else ""
            val configuredToken = if (BuildConfig.DEBUG) app.preferences.getString("backend_token", "").orEmpty() else ""
            val useTestServer = validBackend(configuredBase) && configuredToken.length >= 32
            val base = if (useTestServer) configuredBase else "https://soundly-reel-api.onrender.com"
            val token = configuredToken.takeIf { useTestServer }
            try {
                setForeground(ForegroundInfo(progressId, notification("Adding audio to your library...").setOngoing(true).build(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
            } catch (_: IllegalStateException) {
                // Android can defer foreground starts. The bounded worker can finish in its regular execution window.
            }
            val service = ReelService(base, token)
            val data = service.resolve(reel, code)
            val media = File.createTempFile("reel-", ".m4a", library.work)
            var draft: Draft? = null
            try {
                service.download(data, media)
                val caption = data.optional("caption").orEmpty()
                val title = data.optional("audioTitle")
                val artist = data.optional("artist")
                val draftDetails = Sound(name = reelName(code, title, artist, caption, data.optional("creator")),
                    sourceApp = "Instagram", sourceUrl = reel, sourceCaption = caption)
                val decoded = library.draft(media, draftDetails)
                draft = decoded
                val transcript = if (hasUsefulReelMetadata(title, artist, caption)) null
                    else transcribeReelSpeech(app, decoded.pcm)
                val preferredName = reelName(code, title, artist, caption, data.optional("creator"), transcript)
                val name = if (library.dao.hasName(preferredName)) "${preferredName.take(45).trimEnd()} · $code" else preferredName
                val details = Sound(name = name, sourceApp = "Instagram", sourceUrl = reel, sourceCaption = caption)
                val sound = library.save(draft.pcm, Edit(0, draft.pcm.duration), details, 128000, {}, media)
                check(library.file(sound) != null)
                resultNotification("Audio saved to Verya.", sound.id, reel)
                Result.success()
            } finally {
                media.delete()
                draft?.pcm?.file?.delete()
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            if (BuildConfig.DEBUG) android.util.Log.w("SoundlyReel", ex.javaClass.simpleName + " at " +
                ex.stackTrace.take(10).joinToString(" | ") { "${it.className}:${it.lineNumber}" })
            val detail = when (ex) {
                is ReelFailure -> ex
                is IOException -> ReelFailure("Could not reach the import server. Check your connection.", true)
                else -> ReelFailure(friendlyError(ex), false)
            }
            if (detail.retryable && runAttemptCount < 2 && ex is IOException &&
                !detail.reason.startsWith("Configure")) {
                Result.retry()
            } else {
                resultNotification(detail.reason, null, reel, detail.retryable)
                Result.failure(workDataOf("error" to detail.reason))
            }
        }
    }

    private fun notification(title: String) = Notification.Builder(app, channel)
        .setSmallIcon(R.drawable.wave).setContentTitle(title).setOnlyAlertOnce(true)

    private fun resultNotification(title: String, sound: String?, reel: String, retry: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return
        fun action(mode: String): PendingIntent {
            val intent = Intent(app, ImportNotificationActivity::class.java)
                .setAction(if (mode == "retry") RETRY_ACTION else IMPORT_ACTION)
                .setData(android.net.Uri.parse("soundly://import/${id}/$mode"))
                .putExtra("mode", mode).putExtra("sound", sound).putExtra("reel", reel)
            return PendingIntent.getActivity(app, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        }
        val builder = notification(title).setAutoCancel(true).setContentIntent(action("open"))
        if (sound != null) {
            builder.addAction(Notification.Action.Builder(null, "Play", action("play")).build())
            builder.addAction(Notification.Action.Builder(null, "Open library", action("open")).build())
            builder.addAction(Notification.Action.Builder(null, "Share to WhatsApp", action("share")).build())
        } else if (retry) builder.addAction(Notification.Action.Builder(null, "Retry", action("retry")).build())
        try { manager.notify(resultId, builder.build()) } catch (_: SecurityException) { }
    }
}

private class ReelService(private val base: String, private val token: String?) {
    private val importsPath = if (token == null) "/api/v1/public/imports" else "/api/v1/imports"
    private fun connect(path: String): HttpURLConnection =
        (URL(base + path).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10000
            readTimeout = 15000
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
        }

    private suspend fun json(path: String, body: JSONObject? = null): JSONObject {
        val connection = connect(path)
        try {
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val result = stream?.use {
                val out = java.io.ByteArrayOutputStream()
                copyBounded(it, out, 64 * 1024)
                runCatching { JSONObject(out.toString("UTF-8")) }.getOrNull()
            }
            if (status !in 200..299) throw failure(result?.optJSONObject("error"), status)
            return result ?: throw ReelFailure("The import server returned an invalid response.", false)
        } finally { connection.disconnect() }
    }

    suspend fun resolve(reel: String, code: String): JSONObject = withTimeoutOrNull(175000) {
        val job = json(importsPath, JSONObject().put("url", reel)).optString("jobId")
        if (!Regex("[a-f0-9]{32}").matches(job)) throw ReelFailure("The import server returned an invalid job.", false)
        val path = "$importsPath/$job"
        repeat(85) {
            val data = json(path)
            when (data.optString("state")) {
                "Completed" -> {
                    if (data.optString("downloadUrl") != "$path/media" || data.optString("reelId") != code ||
                        data.optString("mimeType") !in setOf("audio/mp4", "video/mp4", "audio/mpeg")) {
                        throw ReelFailure("The server returned unexpected media.", false)
                    }
                    return@withTimeoutOrNull data
                }
                "Failed" -> throw failure(data.optJSONObject("error"), 422)
                "Queued", "Resolving", "Downloading", "Processing" -> delay(2000)
                else -> throw ReelFailure("The import server returned an unknown status.", false)
            }
        }
        null
    } ?: throw ReelFailure("The Reel import timed out.", true)

    suspend fun download(data: JSONObject, target: File) {
        val connection = connect(data.getString("downloadUrl"))
        try {
            val status = connection.responseCode
            if (status != 200) throw failure(null, status)
            if (connection.contentLengthLong > MAX_DOWNLOAD) throw ReelFailure("The audio file is too large.", false)
            connection.inputStream.use { input ->
                target.outputStream().buffered().use { copyBounded(input, it, MAX_DOWNLOAD, target) }
            }
            if (target.length() == 0L) throw ReelFailure("The server returned an empty file.", true)
        } finally { connection.disconnect() }
    }

    private fun failure(error: JSONObject?, status: Int) = ReelFailure(
        error?.optional("message")?.take(150) ?: when (status) {
            401 -> "The Verya server rejected the access token."
            404 -> "Reel importing is temporarily unavailable."
            429 -> "The import server is busy. Try again shortly."
            else -> "The import server returned HTTP $status."
        }, error?.optBoolean("retryable") == true || status in setOf(404, 429, 502, 503, 504))
}

private fun JSONObject.optional(key: String) = if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

