package com.ljyh.mei.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.MediaItem
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.ljyh.mei.BuildConfig
import com.ljyh.mei.R
import com.ljyh.mei.utils.middleImage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.FileNotFoundException
import java.io.IOException

/** Serve only individually granted covers. Coil owns the memory and disk caches. */
class ArtworkContentProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException()
        val segments = uri.pathSegments
        if (mode != "r" || segments.size != 2 || segments.first() != "browse") {
            throw FileNotFoundException("Invalid artwork request")
        }
        val url = segments.last()
        // Return the pipe immediately so image loading never occupies a Binder thread.
        return openPipeHelper(uri, "image/png", null, url) { output, _, _, _, _ ->
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(output).use { stream ->
                    val request = ImageRequest.Builder(context)
                        .data(url)
                        .size(300)
                        .allowHardware(false)
                        .build()
                    val image = runBlocking {
                        withTimeoutOrNull(2_500L) { SingletonImageLoader.get(context).execute(request).image }
                    }
                    if (image != null) {
                        image.toBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream)
                    } else {
                        context.resources.openRawResource(R.drawable.ic_aa_artwork_placeholder).use { it.copyTo(stream) }
                    }
                }
            } catch (_: IOException) {
                // The browser may close its end when the row scrolls off screen.
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "image/png"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.aa.artwork"

        fun browseUri(url: String): Uri {
            val artwork = if ('?' in url || '#' in url) url else url.middleImage()
            return Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath("browse").appendPath(artwork).build()
        }

        fun grantRead(context: Context, browserPackage: String, item: MediaItem) {
            val uri = item.mediaMetadata.artworkUri ?: return
            if (uri.authority != AUTHORITY || browserPackage == context.packageName) return
            try {
                context.grantUriPermission(browserPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (error: SecurityException) {
                Timber.w(error, "Unable to grant browser artwork access")
            }
        }
    }
}
