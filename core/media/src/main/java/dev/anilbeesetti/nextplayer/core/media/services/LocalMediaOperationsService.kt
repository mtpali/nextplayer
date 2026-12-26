package dev.anilbeesetti.nextplayer.core.media.services

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.system.Os
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.anilbeesetti.nextplayer.core.common.extensions.deleteMedia
import dev.anilbeesetti.nextplayer.core.common.extensions.getFilenameFromUri
import dev.anilbeesetti.nextplayer.core.common.extensions.getPath
import dev.anilbeesetti.nextplayer.core.common.extensions.isValidFileName
import dev.anilbeesetti.nextplayer.core.common.extensions.scanPaths
import dev.anilbeesetti.nextplayer.core.common.extensions.updateMedia
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@org.koin.core.annotation.Single
class LocalMediaOperationsService(private val context: Context) : MediaOperationsService {

    private lateinit var activity: Activity
    private val contentResolver = context.contentResolver
    private val activityRequestMutex = Mutex()
    private var pendingActivityResult: CompletableDeferred<Boolean>? = null
    private var mediaRequestLauncher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var writePermissionLauncher: ActivityResultLauncher<String>? = null

    override fun initialize(activity: ComponentActivity) {
        initialize(
            activity,
            activity.activityResultRegistry,
        )
    }

    internal fun initialize(activity: ComponentActivity, registry: ActivityResultRegistry) {
        this.activity = activity
        mediaRequestLauncher = activity.registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult(),
            registry,
        ) { result ->
            pendingActivityResult?.complete(result.resultCode == Activity.RESULT_OK)
        }
        writePermissionLauncher = activity.registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
            registry,
        ) { granted -> pendingActivityResult?.complete(granted) }
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (this@LocalMediaOperationsService.activity === activity) {
                    pendingActivityResult?.complete(false)
                    mediaRequestLauncher = null
                    writePermissionLauncher = null
                }
            }
        })
    }

    override suspend fun deleteMedia(uris: List<Uri>, permanently: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            return@withContext try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (permanently) deleteMediaR(uris) else trashMediaR(uris)
                } else {
                    deleteMediaBelowR(uris)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }

    /** Keep a cancelled request registered until its result arrives, so it cannot finish a later request. */
    private suspend fun awaitActivityResult(launch: () -> Unit): Boolean =
        withContext(Dispatchers.Main.immediate) {
            activityRequestMutex.withLock {
                val result = CompletableDeferred<Boolean>()
                pendingActivityResult = result
                try {
                    launch()
                    withContext(NonCancellable) { result.await() }
                } finally {
                    pendingActivityResult = null
                }
            }
        }

    private suspend fun requestMediaPermission(intent: PendingIntent): Boolean =
        mediaRequestLauncher != null && awaitActivityResult {
            checkNotNull(mediaRequestLauncher).launch(IntentSenderRequest.Builder(intent).build())
        }

    private suspend fun requestLegacyWritePermission(): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        if (writePermissionLauncher == null) return false
        return awaitActivityResult {
            checkNotNull(writePermissionLauncher).launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    override suspend fun renameMedia(uri: Uri, to: String): Boolean = withContext(Dispatchers.IO) {
        if (!to.isValidFileName()) return@withContext false
        return@withContext if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            renameMediaR(
                uri,
                to,
            )
        } else {
            renameMediaBelowR(
                uri,
                to,
            )
        }
    }

    override suspend fun shareMedia(uris: List<Uri>) {
        val intent = Intent.createChooser(
            Intent().apply {
                type = "video/*"
                action = Intent.ACTION_SEND_MULTIPLE
                putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM,
                    ArrayList(uris),
                )
            },
            null,
        )
        activity.startActivity(intent)
    }

    override suspend fun moveMedia(targets: Map<Uri, File>): Map<Uri, File?> = moveMedia(
        targets,
        onMoveCommitted = null,
    )

    /**
     * The internal callback is a deterministic synchronization seam for commit-boundary tests.
     * Production calls use [moveMedia] and pay no callback cost.
     */
    internal suspend fun moveMedia(
        targets: Map<Uri, File>,
        onMoveCommitted: (suspend (Uri) -> Unit)?,
    ): Map<Uri, File?> {
        val uris = targets.keys.toList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mediaStoreUris = uris.filter { it.authority == MediaStore.AUTHORITY }
            if (mediaStoreUris.isNotEmpty()) {
                val granted = try {
                    requestWriteAccessR(mediaStoreUris)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (!granted) return targets.keys.associateWith { null }
            }
        }

        val callerJob = currentCoroutineContext()[Job]
        return withContext(NonCancellable) {
            withContext(Dispatchers.IO) io@{
                val movedFiles = linkedMapOf<Uri, File?>()
                val entries = targets.entries.iterator()
                var moveCommitted = false
                while (entries.hasNext()) {
                    val (uri, destination) = entries.next()
                    val movedFile = try {
                        callerJob?.ensureActive()
                        val sourceFile = context.getPath(uri)?.let { File(it) }
                        if (sourceFile == null) {
                            null
                        } else {
                            destination.parentFile?.mkdirs()
                            moveFileWithoutOverwrite(
                                sourceFile,
                                destination,
                            ) {
                                callerJob?.ensureActive()
                            }
                        }
                    } catch (e: CancellationException) {
                        if (!moveCommitted) throw e
                        movedFiles[uri] = null
                        while (entries.hasNext()) movedFiles[entries.next().key] = null
                        return@io movedFiles
                    } catch (e: Exception) {
                        null
                    }
                    movedFiles[uri] = movedFile
                    moveCommitted = moveCommitted || movedFile != null
                    if (movedFile != null) onMoveCommitted?.invoke(uri)
                }
                movedFiles
            }
        }
    }

    /** Copies into an exclusively-created destination before atomically committing source deletion. */
    internal fun moveFileWithoutOverwrite(
        source: File,
        destination: File,
        ensureActive: () -> Unit,
    ): File? {
        if (!source.exists() || !destination.createNewFile()) return null
        val expectedBytes = source.length()

        val copiedBytes = try {
            source.inputStream().use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(
                            buffer,
                            0,
                            read,
                        )
                        copied += read
                    }
                    output.fd.sync()
                    ensureActive()
                    copied
                }
            }
        } catch (e: CancellationException) {
            destination.delete()
            throw e
        } catch (e: Exception) {
            destination.delete()
            return null
        }

        // Cancellation before this point rolls back the destination. From here, the move is committed.
        if (copiedBytes != expectedBytes || !source.delete()) {
            destination.delete()
            return null
        }
        return destination
    }

    override fun transferMedia(
        uris: List<Uri>,
        folderUri: Uri,
        mode: TransferMode,
    ): Flow<TransferEvent> = flow {
        val destinationDir = folderUri.toTreeDocumentUri()

        // Moving a file into the folder it already lives in is a no-op, so keep those aside.
        val (sameFolder, sources) = if (mode == TransferMode.MOVE) {
            uris.partition {
                isInFolder(
                    uri = it,
                    folderDocUri = destinationDir,
                )
            }
        } else {
            emptyList<Uri>() to uris
        }

        if (mode == TransferMode.MOVE && sources.isNotEmpty()) {
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                requestWriteAccessR(uris = sources.filter { it.authority == MediaStore.AUTHORITY })
            } else {
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED ||
                    requestLegacyWritePermission()
            }
            if (!granted) {
                emit(
                    TransferEvent.Completed(
                        result = TransferResult(
                            succeeded = 0,
                            failed = sources.size,
                            sameFolderSkipped = sameFolder.size,
                        ),
                    ),
                )
                return@flow
            }
        }

        val sizes = sources.map { sizeOf(uri = it) }
        val overallTotal = sizes.sum()

        val createdPaths = mutableListOf<String>()
        var originalsNotDeleted = false
        var overallCopied = 0L
        var succeeded = 0

        sources.forEachIndexed { index, source ->
            val name = context.getFilenameFromUri(uri = source).takeIf { it.isNotBlank() }
            val currentTotal = sizes[index]

            fun progress(copied: Long) = TransferProgress(
                totalFiles = sources.size,
                currentIndex = index,
                currentName = name,
                currentBytesCopied = copied,
                currentBytesTotal = currentTotal,
                overallBytesCopied = overallCopied + copied,
                overallBytesTotal = overallTotal,
            )

            emit(TransferEvent.Progress(progress = progress(copied = 0)))
            if (name == null) return@forEachIndexed

            if (mode == TransferMode.MOVE) {
                when (
                    moveWithinVolume(
                        source = source,
                        destinationDir = destinationDir,
                    )
                ) {
                    DirectMoveResult.MOVED -> {
                        succeeded++
                        emit(TransferEvent.Progress(progress = progress(copied = currentTotal)))
                        overallCopied += currentTotal
                        return@forEachIndexed
                    }

                    DirectMoveResult.FAILED -> return@forEachIndexed

                    DirectMoveResult.FALLBACK -> Unit
                }
            }

            val copied =
                copyToDocument(
                    source = source,
                    destinationDir = destinationDir,
                    name = name,
                    expectedSize = currentTotal,
                ) { copiedSoFar ->
                    emit(TransferEvent.Progress(progress = progress(copied = copiedSoFar)))
                } ?: return@forEachIndexed

            succeeded++
            overallCopied += copied.bytes
            context.getPath(copied.uri)?.let { createdPaths.add(element = it) }
            if (mode == TransferMode.MOVE) {
                // Finish each committed move even if cancellation arrives after the copy.
                val deleted = withContext(NonCancellable) {
                    contentResolver.deleteMedia(uri = source)
                }
                originalsNotDeleted = originalsNotDeleted || !deleted
            }
        }

        if (createdPaths.isNotEmpty()) context.scanPaths(paths = createdPaths)

        emit(
            TransferEvent.Completed(
                result = TransferResult(
                    succeeded = succeeded,
                    failed = sources.size - succeeded,
                    sameFolderSkipped = sameFolder.size,
                    originalsNotDeleted = originalsNotDeleted,
                ),
            ),
        )
    }.flowOn(Dispatchers.IO)

    private fun isInFolder(uri: Uri, folderDocUri: Uri): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val target = folderDocUri.mediaStoreFolder()
            val source = mediaStoreLocation(uri = uri)
            if (target != null && source != null) return target == source.folder
        }
        val folderPath =
            runCatching { context.getPath(uri = folderDocUri) }.getOrNull() ?: return false
        val filePath = runCatching { context.getPath(uri = uri) }.getOrNull() ?: return false
        return File(filePath).parent == folderPath
    }

    private enum class DirectMoveResult { MOVED, FALLBACK, FAILED }

    private data class StorageFolder(val volume: String, val relativePath: String)
    private data class MediaStoreLocation(val folder: StorageFolder, val path: String)

    private fun Uri.mediaStoreFolder(): StorageFolder? {
        if (authority != "com.android.externalstorage.documents") return null
        val parts = DocumentsContract.getDocumentId(this).split(
            ':',
            limit = 2,
        )
        if (parts.size != 2) return null
        val path = parts[1].trimEnd('/')
        if (path.isEmpty() || path.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            return null
        }
        return StorageFolder(
            volume = if (parts[0].equals(
                    "primary",
                    ignoreCase = true,
                )
            ) {
                "external_primary"
            } else {
                parts[0].lowercase(Locale.ROOT)
            },
            relativePath = "$path/",
        )
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreLocation(uri: Uri): MediaStoreLocation? {
        if (uri.authority != MediaStore.AUTHORITY) return null
        return runCatching {
            contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.VOLUME_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DATA,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val volume = cursor.getString(0) ?: return@use null
                val folder = cursor.getString(1) ?: return@use null
                val path = cursor.getString(2) ?: return@use null
                MediaStoreLocation(
                    folder = StorageFolder(
                        volume = volume,
                        relativePath = folder,
                    ),
                    path = path,
                )
            }
        }.getOrNull()
    }

    private suspend fun moveWithinVolume(source: Uri, destinationDir: Uri): DirectMoveResult {
        if (source.authority != MediaStore.AUTHORITY) return DirectMoveResult.FALLBACK
        val target = destinationDir.mediaStoreFolder() ?: return DirectMoveResult.FALLBACK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val before = mediaStoreLocation(uri = source) ?: return DirectMoveResult.FALLBACK
            if (before.folder.volume != target.volume || !File(before.path).isFile) {
                return DirectMoveResult.FALLBACK
            }
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                val updated = contentResolver.updateMedia(
                    uri = source,
                    contentValues = ContentValues().apply {
                        put(
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            target.relativePath,
                        )
                    },
                )
                if (updated) {
                    DirectMoveResult.MOVED
                } else {
                    // A provider failure can happen after the file has already moved.
                    val after = mediaStoreLocation(uri = source)
                    when {
                        after?.folder == target && File(after.path).isFile -> DirectMoveResult.MOVED
                        after == before && File(before.path).isFile -> DirectMoveResult.FALLBACK
                        else -> DirectMoveResult.FAILED
                    }
                }
            }
        }

        if (target.volume != "external_primary") return DirectMoveResult.FALLBACK
        val sourceFile = context.getPath(uri = source)?.let { File(it) }
            ?: return DirectMoveResult.FALLBACK
        val folder = File(
            Environment.getExternalStorageDirectory(),
            target.relativePath,
        )
        val sameFilesystem = runCatching {
            Os.stat(sourceFile.path).st_dev == Os.stat(folder.path).st_dev
        }.getOrDefault(false)
        if (!sameFilesystem) return DirectMoveResult.FALLBACK
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            moveLegacyFile(
                source,
                sourceFile,
                folder,
            )
        }
    }

    private suspend fun moveLegacyFile(
        uri: Uri,
        source: File,
        folder: File,
        newName: String? = null,
    ): DirectMoveResult {
        var destination = File(
            folder,
            newName ?: source.name,
        )
        var suffix = 0
        var reserved = false
        var moved = false
        var rollbackReserved = false
        try {
            while (!destination.createNewFile()) {
                if (newName != null) return DirectMoveResult.FAILED
                suffix++
                val extension = source.extension.takeIf {
                    it.isNotEmpty()
                }?.let { ".$it" }.orEmpty()
                destination = File(
                    folder,
                    "${source.nameWithoutExtension} ($suffix)$extension",
                )
            }
            reserved = true
            if (!source.renameTo(destination)) return DirectMoveResult.FALLBACK
            reserved = false
            moved = true
            if (contentResolver.updateMedia(
                    uri = uri,
                    contentValues = ContentValues().apply {
                        put(
                            MediaStore.MediaColumns.DATA,
                            destination.path,
                        )
                        put(
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            destination.name,
                        )
                        if (newName != null) {
                            put(
                                MediaStore.MediaColumns.TITLE,
                                destination.name,
                            )
                        }
                    },
                )
            ) {
                return DirectMoveResult.MOVED
            }
            val storedPath = runCatching { context.getPath(uri = uri) }.getOrNull()
            if (storedPath == destination.path) return DirectMoveResult.MOVED
            if (storedPath != source.path) return DirectMoveResult.FAILED
            // Roll back only into a path reserved by this move, never over another file.
            if (!source.createNewFile()) return DirectMoveResult.FAILED
            rollbackReserved = true
            if (!destination.renameTo(source)) return DirectMoveResult.FAILED
            rollbackReserved = false
            return DirectMoveResult.FALLBACK
        } catch (_: Exception) {
            return if (moved) DirectMoveResult.FAILED else DirectMoveResult.FALLBACK
        } finally {
            if (reserved) destination.delete()
            if (rollbackReserved) source.delete()
        }
    }

    private data class CopyResult(val uri: Uri, val bytes: Long)

    private suspend fun copyToDocument(
        source: Uri,
        destinationDir: Uri,
        name: String,
        expectedSize: Long,
        onProgress: suspend (Long) -> Unit,
    ): CopyResult? {
        val mimeType = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(File(name).extension.lowercase()) ?: "video/*"
        val destUri = runCatching {
            DocumentsContract.createDocument(
                contentResolver,
                destinationDir,
                mimeType,
                name,
            )
        }.getOrNull() ?: return null

        return try {
            val bytes = contentResolver.openInputStream(source)?.use { input ->
                contentResolver.openOutputStream(destUri)?.use { output ->
                    copyStream(
                        input = input,
                        output = output,
                        expectedTotal = expectedSize,
                        onCopied = onProgress,
                    )
                } ?: error(message = "Unable to open output stream for $destUri")
            } ?: error(message = "Unable to open input stream for $source")
            check(value = expectedSize <= 0 || bytes == expectedSize) {
                "Incomplete copy of $source"
            }
            CopyResult(
                uri = destUri,
                bytes = bytes,
            )
        } catch (e: CancellationException) {
            deleteDocumentQuietly(uri = destUri)
            throw e
        } catch (e: Exception) {
            deleteDocumentQuietly(uri = destUri)
            null
        }
    }

    private fun deleteDocumentQuietly(uri: Uri) {
        runCatching {
            DocumentsContract.deleteDocument(
                contentResolver,
                uri,
            )
        }
    }

    private fun Uri.toTreeDocumentUri(): Uri = DocumentsContract.buildDocumentUriUsingTree(
        this,
        DocumentsContract.getTreeDocumentId(this),
    )

    private fun sizeOf(uri: Uri): Long = runCatching {
        contentResolver.openFileDescriptor(
            uri,
            "r",
        )?.use {
            it.statSize.coerceAtLeast(minimumValue = 0)
        }
    }.getOrNull() ?: 0L

    private suspend fun copyStream(
        input: InputStream,
        output: OutputStream,
        expectedTotal: Long,
        onCopied: suspend (Long) -> Unit,
    ): Long {
        val buffer = ByteArray(size = DEFAULT_BUFFER_SIZE)
        val reportThreshold = maxOf(
            a = expectedTotal / 100,
            b = 64L * 1024,
        )
        var copied = 0L
        var lastReported = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            output.write(
                buffer,
                0,
                read,
            )
            copied += read
            if (copied - lastReported >= reportThreshold) {
                onCopied(copied)
                lastReported = copied
            }
        }
        output.flush()
        onCopied(copied)
        return copied
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun requestWriteAccessR(uris: List<Uri>): Boolean = runMediaWriteRequests(
        uris = uris.filter {
            context.checkUriPermission(
                it,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            ) != PackageManager.PERMISSION_GRANTED
        },
        itemExists = ::mediaExists,
        request = ::requestWriteR,
    )

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun requestWriteR(uris: List<Uri>): Boolean = requestMediaPermission(
        MediaStore.createWriteRequest(
            contentResolver,
            uris,
        ),
    )

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun deleteMediaR(uris: List<Uri>): Boolean = runMediaRequests(
        items = uris,
        itemExists = ::mediaExists,
        request = ::requestDeleteR,
    )

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun trashMediaR(uris: List<Uri>, trashed: Boolean = true): Boolean =
        runMediaRequests(
            items = uris,
            itemExists = ::mediaExists,
            request = {
                requestTrashR(
                    it,
                    trashed,
                )
            },
        )

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun requestTrashR(uris: List<Uri>, trashed: Boolean): Boolean =
        requestMediaPermission(
            MediaStore.createTrashRequest(
                contentResolver,
                uris,
                trashed,
            ),
        )

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun requestDeleteR(uris: List<Uri>): Boolean = requestMediaPermission(
        MediaStore.createDeleteRequest(
            contentResolver,
            uris,
        ),
    )

    private fun mediaExists(uri: Uri): Boolean {
        val cursor = checkNotNull(
            contentResolver.query(
                uri,
                arrayOf(BaseColumns._ID),
                null,
                null,
                null,
            ),
        ) { "Unable to check whether the video exists" }
        return cursor.use { it.moveToFirst() }
    }

    private suspend fun deleteMediaBelowR(uris: List<Uri>): Boolean {
        if (uris.isEmpty()) return true
        val legacyStorage =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Environment.isExternalStorageLegacy()
        if (legacyStorage && !requestLegacyWritePermission()) return false

        return uris.distinct().map { uri ->
            val deleted = try {
                contentResolver.delete(
                    uri,
                    null,
                    null,
                )
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    e is RecoverableSecurityException
                ) {
                    if (!requestMediaPermission(e.userAction.actionIntent)) return false
                    contentResolver.delete(
                        uri,
                        null,
                        null,
                    )
                } else {
                    throw e
                }
            }
            deleted > 0 || !mediaExists(uri)
        }.all { it }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun renameMediaR(uri: Uri, to: String): Boolean {
        if (!requestWriteR(listOf(uri))) return false
        return contentResolver.updateMedia(
            uri = uri,
            contentValues = ContentValues().apply {
                put(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    to,
                )
            },
        )
    }

    private suspend fun renameMediaBelowR(uri: Uri, to: String): Boolean {
        val source = runCatching {
            context.getPath(uri = uri)?.let(::File)
        }.getOrNull() ?: return false
        val folder = source.parentFile ?: return false
        if (source.name == to) return source.isFile
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            moveLegacyFile(
                uri = uri,
                source = source,
                folder = folder,
                newName = to,
            ) == DirectMoveResult.MOVED
        }
    }
}
