package org.fossify.documents.extensions

import android.content.Context
import android.net.Uri
import org.fossify.documents.data.RecentDocumentCopies
import org.fossify.documents.helpers.Config

val Context.config: Config get() = Config.newInstance(applicationContext)

internal fun Context.shareableUri(uri: Uri): Uri {
    return RecentDocumentCopies(this).shareableUri(uri)
}
