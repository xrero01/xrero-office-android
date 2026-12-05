package com.xrero.office.files

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract

/** A document the system picker or "save to" screen returned, with the grant flags it came with. */
data class PickedDocument(val uri: Uri, val flags: Int)

/**
 * Browse / Open a PDF: the system picker (ACTION_OPEN_DOCUMENT), which reaches Drive, OneDrive, Downloads and the
 * "Xrero Office" root without any storage permission. Input: the MIME types to offer (null = every openable format).
 * Hand the result to [XreroFiles.openPicked].
 */
class OpenOfficeDocument : ActivityResultContract<Array<String>?, PickedDocument?>() {
    override fun createIntent(context: Context, input: Array<String>?): Intent {
        val types = input ?: OfficeFormats.openMimeTypes
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (types.size == 1) types[0] else "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, types)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): PickedDocument? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return PickedDocument(uri, intent.flags)
    }
}

/**
 * Save As / Export: the system "save to" screen (ACTION_CREATE_DOCUMENT), opening in the Xrero Office folder, with
 * the suggested name and the format's MIME type. Only formats the converter writes are offered ([OfficeFormats.saveAs],
 * [OfficeFormats.export]). Hand the result and the converted bytes to [SafSave.writeCopy].
 */
class CreateOfficeDocument : ActivityResultContract<CreateOfficeDocument.Request, PickedDocument?>() {
    data class Request(val suggestedName: String, val format: OfficeFormat, val initialLocation: Uri? = null)

    override fun createIntent(context: Context, input: Request): Intent {
        val name = FileNames.withExtension(
            FileNames.clean(FileNames.base(input.suggestedName), XreroFiles.defaultBase(context, input.format.kind)),
            input.format,
        )
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.format.mime
            putExtra(Intent.EXTRA_TITLE, name)
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, input.initialLocation ?: SafSave.initialLocation(context))
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): PickedDocument? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return PickedDocument(uri, intent.flags)
    }
}
