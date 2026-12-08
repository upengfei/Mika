package com.wangzan101.mika.task

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.AttachmentFailureReason
import com.wangzan101.mika.cap.sandbox.Attachments
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.core.cap.devicefiles.DeviceDirectoryHint
import com.wangzan101.mika.core.cap.devicefiles.DeviceFileEntry
import com.wangzan101.mika.core.cap.devicefiles.DeviceFileImport
import com.wangzan101.mika.core.cap.devicefiles.DeviceFilePage
import com.wangzan101.mika.core.cap.devicefiles.DeviceFileSearchQuery
import com.wangzan101.mika.core.cap.devicefiles.DeviceFileSearchResult
import com.wangzan101.mika.core.cap.devicefiles.DeviceFilesPort
import com.wangzan101.mika.core.workspace.SandboxError
import com.wangzan101.mika.ui.PhotoAccess
import com.wangzan101.mika.ui.RecentPhotos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Add the photos Android has granted access to alongside explicitly selected device directories. */
internal class DevicePhotoAlbum(
    private val context: Context,
    private val dirs: SandboxDirs,
    private val sandbox: AndroidSandbox,
    private val files: DeviceFilesPort,
) : DeviceFilesPort by files {
    private val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    override suspend fun listDirectoryHints(): List<DeviceDirectoryHint> {
        val hints = files.listDirectoryHints()
        return if (canRead()) hints + DeviceDirectoryHint(ROOT, "相册", "照片和截图，可直接复制到当前对话工作区。", "preset", "ok") else hints
    }

    override suspend fun list(path: String?, cursor: String?, limit: Int): DeviceFilePage = when (path) {
        ROOT -> withContext(Dispatchers.IO) {
            val after = cursor?.toLongOrNull() ?: if (cursor == null) Long.MAX_VALUE else throw failure("invalid", "Invalid photo cursor.")
            val page = query(after, limit + 1)
            DeviceFilePage(page.take(limit).map { it.second }, if (page.size > limit) page[limit - 1].first.toString() else null)
        }
        null -> {
            val roots = files.list(null, null, 128).entries
            val visible = if (canRead()) listOf(DeviceFileEntry("相册", ROOT, true)) + roots else roots
            val start = if (cursor == null) 0 else cursor.toIntOrNull()?.takeIf { it in 0..visible.size }
                ?: throw failure("invalid", "Invalid device folder cursor.")
            val entries = visible.drop(start).take(limit)
            val next = (start + entries.size).takeIf { it < visible.size }
            DeviceFilePage(entries, next?.toString())
        }
        else -> files.list(path, cursor, limit)
    }

    override suspend fun search(query: DeviceFileSearchQuery): DeviceFileSearchResult {
        if (query.path != ROOT) return files.search(query)
        return withContext(Dispatchers.IO) {
            val started = SystemClock.elapsedRealtime()
            val photos = query(Long.MAX_VALUE, query.maxEntries + 1)
            val name = query.name
            val extension = query.extension?.trimStart('.')
            val modifiedAfter = query.modifiedAfter
            val modifiedBefore = query.modifiedBefore
            val results = mutableListOf<DeviceFileEntry>()
            var visited = 0
            for ((_, photo) in photos.take(query.maxEntries)) {
                if (SystemClock.elapsedRealtime() - started >= query.timeoutMs) {
                    return@withContext DeviceFileSearchResult(results, visited, true, "timeout")
                }
                visited++
                if (name != null && !photo.name.contains(name, ignoreCase = true)) continue
                if (extension != null && !photo.name.endsWith(".$extension", ignoreCase = true)) continue
                val modified = photo.modifiedAt
                if (modifiedAfter != null && (modified == null || modified < modifiedAfter)) continue
                if (modifiedBefore != null && (modified == null || modified > modifiedBefore)) continue
                results += photo
            }
            val truncated = photos.size > visited
            DeviceFileSearchResult(results, visited, truncated, "max_entries".takeIf { truncated })
        }
    }

    override suspend fun importFile(path: String, workspace: String): DeviceFileImport {
        if (!path.startsWith("$ROOT/")) return files.importFile(path, workspace)
        requireAccess()
        val id = path.removePrefix("$ROOT/").toLongOrNull()?.takeIf { it >= 0 }
            ?: throw failure("invalid", "Invalid photo identifier.")
        val uri = ContentUris.withAppendedId(collection, id)
        val result = Attachments.importInto(context, listOf(uri), dirs.workspace(workspace), dirs.gate, dirs.tree, sandbox::freeBytes) {
            sandbox.workspaceBytes(workspace)
        }
        val (file, size) = result.added.singleOrNull() ?: throw when (result.failures.firstOrNull()?.reason) {
            AttachmentFailureReason.TOO_LARGE -> failure("too_large", "Photo exceeds the workspace import limit.")
            AttachmentFailureReason.LOW_DEVICE_SPACE -> failure("low_device_space", "There is insufficient free device space.")
            AttachmentFailureReason.WORKSPACE_LIMIT -> failure("workspace_limit", "The workspace has reached its storage limit.")
            else -> failure("device_file_io", "The photo could not be copied.")
        }
        return DeviceFileImport(file, size)
    }

    private fun query(after: Long, limit: Int): List<Pair<Long, DeviceFileEntry>> {
        requireAccess()
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_MODIFIED)
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${columns[0]} < ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(after.toString()))
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(columns[0]))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        return context.contentResolver.query(collection, columns, args, null)?.use { cursor ->
            buildList {
                while (size < limit && cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    add(id to DeviceFileEntry(cursor.getString(1) ?: "photo.jpg", "$ROOT/$id", false,
                        size = if (cursor.isNull(2)) null else cursor.getLong(2),
                        modifiedAt = if (cursor.isNull(3)) null else cursor.getLong(3) * 1_000))
                }
            }
        } ?: throw failure("device_file_io", "The photo library could not be read.")
    }

    private fun canRead() = RecentPhotos.access(context) != PhotoAccess.None

    private fun requireAccess() {
        if (!canRead()) throw failure("device_access_denied", "Allow access to photos in the attachment panel.")
    }

    private fun failure(code: String, message: String) = SandboxError(code, message, recoverable = true)

    private companion object { const val ROOT = "photo-album" }
}
