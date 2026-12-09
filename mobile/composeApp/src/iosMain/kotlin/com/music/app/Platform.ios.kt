package com.music.app

import androidx.compose.runtime.Composable
import coil3.PlatformContext
import coil3.SingletonImageLoader
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.AVFoundation.AVURLAsset
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSCalendar
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerMode
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.darwin.NSObject
import platform.posix.memcpy

private var activeDocumentDelegate: NSObject? = null
private var activeImageDelegate: NSObject? = null

internal fun topViewController(): UIViewController? {
    val window = UIApplication.sharedApplication.keyWindow
        ?: UIApplication.sharedApplication.windows.firstOrNull { (it as? UIWindow)?.isKeyWindow() == true } as? UIWindow
    var top = window?.rootViewController ?: return null
    while (top.presentedViewController != null) top = top.presentedViewController!!
    return top
}

@Composable
internal actual fun rememberAudioPickerLauncher(
    onPicked: (List<PickedAudio>) -> Unit,
): () -> Unit = {
    val presenter = topViewController()
    if (presenter != null) {
        val delegate = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                activeDocumentDelegate = null
                val picked = didPickDocumentsAtURLs.filterIsInstance<NSURL>().map { url ->
                    PickedAudio(
                        name = url.lastPathComponent ?: "upload.mp3",
                        sizeBytes = fileSizeAt(url.path ?: ""),
                        durationSec = audioDuration(url),
                        handle = url,
                    )
                }
                if (picked.isNotEmpty()) onPicked(picked)
            }

            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                activeDocumentDelegate = null
            }
        }
        activeDocumentDelegate = delegate
        val picker = UIDocumentPickerViewController(
            documentTypes = listOf("public.audio"),
            inMode = UIDocumentPickerMode.UIDocumentPickerModeImport,
        )
        picker.allowsMultipleSelection = true
        picker.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun fileSizeAt(path: String): Long =
    runCatching {
        val attrs = platform.Foundation.NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
        (attrs?.get(platform.Foundation.NSFileSize) as? platform.Foundation.NSNumber)?.longLongValue ?: 0L
    }.getOrDefault(0L)

@OptIn(ExperimentalForeignApi::class)
private fun audioDuration(url: NSURL): Double? =
    runCatching {
        val seconds = CMTimeGetSeconds(AVURLAsset(uRL = url, options = null).duration)
        if (seconds.isNaN() || seconds <= 0.0) null else seconds
    }.getOrNull()

internal actual fun PickedAudio.openChannel(): ByteReadChannel {
    val url = handle as? NSURL ?: throw IllegalStateException("missing file reference")
    val path = url.path ?: throw IllegalStateException("cannot read file")
    val source = SystemFileSystem.source(Path(path)).buffered()
    return CoroutineScope(Dispatchers.Default).writer {
        source.use { src ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = src.readAtMostTo(buffer, 0, buffer.size)
                if (n == -1) break
                channel.writeFully(buffer, 0, n)
            }
        }
    }.channel
}

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { pinned -> memcpy(pinned.addressOf(0), bytes, length) }
    return out
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

internal actual fun appVersionName(): String? = null

internal actual suspend fun clearMediaCaches() {
    withContext(Dispatchers.IO) { SingletonImageLoader.get(PlatformContext.INSTANCE).diskCache?.clear() }
}

internal actual val unplayableMimeTypes: Set<String> = setOf(
    "audio/ogg",
    "application/ogg",
    "audio/opus",
    "audio/webm",
    "audio/x-ms-wma",
)

@Composable
internal actual fun rememberImagePickerLauncher(
    onPicked: (PickedImage) -> Unit,
): () -> Unit = {
    val presenter = topViewController()
    if (presenter != null) {
        val delegate = object : NSObject(), UIImagePickerControllerDelegateProtocol, UINavigationControllerDelegateProtocol {
            override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, *>) {
                activeImageDelegate = null
                picker.dismissViewControllerAnimated(true, completion = null)
                val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage ?: return
                onPicked(PickedImage(name = "avatar.jpg", mimeType = "image/jpeg", handle = image))
            }

            override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
                activeImageDelegate = null
                picker.dismissViewControllerAnimated(true, completion = null)
            }
        }
        activeImageDelegate = delegate
        val picker = UIImagePickerController()
        picker.sourceType = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypePhotoLibrary
        picker.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }
}

internal actual suspend fun PickedImage.readBytes(): ByteArray {
    val image = handle as? UIImage ?: throw IllegalStateException("missing image reference")
    val data = UIImageJPEGRepresentation(image, 0.92) ?: throw IllegalStateException("cannot encode image")
    return data.toByteArray()
}

internal actual fun localTimeLabel(epochMs: Long): String {
    val date = NSDate.dateWithTimeIntervalSince1970(epochMs / 1000.0)
    val formatter = NSDateFormatter()
    formatter.timeStyle = NSDateFormatterShortStyle
    formatter.dateStyle = if (NSCalendar.currentCalendar.isDateInToday(date)) NSDateFormatterNoStyle else NSDateFormatterMediumStyle
    return formatter.stringFromDate(date)
}
