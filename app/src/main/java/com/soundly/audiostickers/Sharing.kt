package com.soundly.audiostickers

import android.app.Activity
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File

data class Incoming(val link: String?, val media: List<Uri>, val invalid: Boolean)
interface SourceResolver { fun resolve(text: String): String? }
object LinkResolver : SourceResolver { override fun resolve(text: String) = sourceLink(text) }

fun incoming(intent: Intent): Incoming {
    val type = intent.type.orEmpty()
    val valid = type == "text/plain" || type.startsWith("video/") || type.startsWith("audio/")
    if (!valid || intent.action !in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
        return Incoming(null, emptyList(), true)
    }
    val attachments = linkedSetOf<Uri>()
    val single = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    if (single != null) attachments.add(single)
    if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
        attachments.addAll(IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty())
    }
    intent.clipData?.let { clip -> repeat(minOf(clip.itemCount, 21)) { clip.getItemAt(it).uri?.let(attachments::add) } }
    val media = attachments.filter { it.scheme == "content" && !it.authority.isNullOrBlank() }
    val url = LinkResolver.resolve(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
    return Incoming(url, media.take(20), media.size != attachments.size || media.size > 20 ||
        (media.isEmpty() && url == null))
}

fun shareAudio(activity: Context, file: File, mime: String, target: String?) {
    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.audio", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(activity.contentResolver, "Soundly audio", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (activity !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (target != null) {
        send.setPackage(target)
        if (runCatching { activity.startActivity(send) }.isSuccess) return
        send.setPackage(null)
    }
    activity.startActivity(Intent.createChooser(send, "Share sound").apply {
        if (activity !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })
}

fun whatsAppPackages() = listOf("com.whatsapp", "com.whatsapp.w4b")

