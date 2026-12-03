package com.evenly.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Narrow one-way cache sharing; the manifest grants access to only the URI in the chooser. */
class InviteQrProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun resolve(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException()
        val name = uri.pathSegments.singleOrNull()?.takeIf(InviteQr::fileNameAllowed)
            ?: throw FileNotFoundException()
        if (uri.scheme != "content" || uri.authority != ctx.packageName + ".inviteqr" ||
            uri.query != null || uri.fragment != null) throw FileNotFoundException()
        return File(File(ctx.cacheDir, InviteQr.directory), name).takeIf(File::isFile)
            ?: throw FileNotFoundException()
    }

    override fun getType(uri: Uri): String {
        resolve(uri)
        return "image/png"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only invite image")
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: android.os.Bundle?): AssetFileDescriptor {
        if (mimeTypeFilter !in listOf("image/png", "image/*", "*/*")) throw FileNotFoundException()
        val file = resolve(uri)
        return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = resolve(uri)
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
            ?.toTypedArray() ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns, 1)
        val row = cursor.newRow()
        for (name in columns) row.add(if (name == OpenableColumns.SIZE) file.length() else "evenly-invite.png")
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
