// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.data.media

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media as AudioMedia
import android.provider.MediaStore.Video.Media as VideoMedia
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.rhshourav.dhvon.data.local.KnownMediaDao
import com.rhshourav.dhvon.data.local.KnownMediaEntity
import com.rhshourav.dhvon.data.settings.SettingsRepository
import com.rhshourav.dhvon.di.ApplicationScope
import com.rhshourav.dhvon.domain.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

sealed interface OpResult {
    data object Done : OpResult
    data class NeedsGrant(val sender: IntentSender) : OpResult
    /** Android 9 and older: deleting needs the legacy WRITE_EXTERNAL_STORAGE permission, which the UI must ask for. */
    data object NeedsStoragePermission : OpResult
    data class Failed(val message: String) : OpResult
}

/**
 * Indexed MediaStore scanner (fast, no file walking) + SAF fallback for un-indexed folders / SD cards.
 * Never needs MANAGE_EXTERNAL_STORAGE: destructive operations go through the system consent dialogs
 * (MediaStore.createDeleteRequest / createWriteRequest).
 */
@Singleton
class MediaRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val knownMedia: KnownMediaDao,
    @ApplicationScope private val scope: CoroutineScope,
) {
    data class Library(
        val videos: List<MediaFile> = emptyList(),
        val audios: List<MediaFile> = emptyList(),
        val loaded: Boolean = false,
    ) {
        val all: List<MediaFile> get() = videos + audios
        fun find(uri: String): MediaFile? = videos.firstOrNull { it.uri == uri } ?: audios.firstOrNull { it.uri == uri }
    }

    private val resolver: ContentResolver = context.contentResolver
    private val _library = MutableStateFlow(Library())
    val library: StateFlow<Library> = _library.asStateFlow()
    private val mutex = Mutex()
    private var started = false

    // ---- folder blocklist ("Do Not Track")
    @Volatile private var blockedNow: Set<String> = emptySet()
    /** URIs of files the last scan hid because their folder is blocked. A MediaStore URI has no path in it, so this is how a playing file is recognised. */
    @Volatile private var blockedUris: Set<String> = emptySet()
    private var lastBlocked: Set<String> = emptySet()

    init { scope.launch { settings.settings.map { it.blockedFolderPaths }.distinctUntilChanged().collect { blockedNow = it } } }

    /** True for a file inside a blocked folder: no history, resume point, checkpoint, NEW badge or last-played entry is kept for it. */
    fun isUriBlocked(uri: String): Boolean = uri in blockedUris || isBlocked(uri, blockedNow)
    fun isFolderBlocked(path: String): Boolean = isBlocked(path, blockedNow)

    /** Begin indexing + live updates. Call once permission is granted (safe to call repeatedly). */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            val saf = settings.settings.map { it.safTrees to it.blockedFolderPaths }.distinctUntilChanged().map { }   // a new / removed folder or block rescans
            merge(flowOf(Unit), mediaChanges(), saf).debounce(700).collect { refresh() }
        }
    }

    suspend fun refresh() = mutex.withLock {
        val prefs = settings.settings.first()
        val trees = prefs.safTrees
        val blocked = prefs.blockedFolderPaths
        val justUnblocked = lastBlocked - blocked      // their files were hidden until now: showing up is not "new"
        lastBlocked = blocked
        val hidden = HashSet<String>()
        val lib = withContext(Dispatchers.IO) {
            val a = runCatching { queryAudio() }.getOrDefault(emptyList()).toMutableList()
            val v = runCatching { queryVideos(a) }.getOrDefault(emptyList()).toMutableList()   // audio-only formats found under Video go to [a]
            runCatching { queryExtraFiles(v, a, blocked) }
            trees.forEach { runCatching { scanTree(it.toUri(), v, a, blocked) } }
            // Blocked folders never reach the library, so folders, search, Home, favourites, NEW badges and the Short Mix all skip them.
            fun visible(list: List<MediaFile>) =
                if (blocked.isEmpty()) list else list.filter { f -> !isBlocked(f.folderPath, blocked).also { if (it) hidden += f.uri } }
            Library(visible(v).sortedByDescending { it.dateModifiedSec }, visible(a).sortedByDescending { it.dateModifiedSec }, true)
        }
        blockedUris = hidden
        runCatching { trackNewMedia(lib.all, justUnblocked) }
        _library.value = lib
    }

    /**
     * NEW-badge bookkeeping, run after every scan (MediaStore + SAF folders).
     *  - first ever scan (known_media empty): the existing library is recorded with isNew = false, so nothing is badged;
     *  - later scans: every URI not seen before is recorded with isNew = true. Known URIs are never touched, so played or
     *    already-seen files are not re-tagged. A scan that found nothing is ignored so a transient empty result can't become the baseline.
     */
    private suspend fun trackNewMedia(files: List<MediaFile>, justUnblocked: Set<String> = emptySet()) {
        if (files.isEmpty()) return
        val known = knownMedia.allUris().toHashSet()
        val baseline = known.isEmpty()
        val now = System.currentTimeMillis()
        val fresh = files.asSequence().distinctBy { it.uri }.filter { it.uri !in known }
            .map { KnownMediaEntity(uri = it.uri, firstSeenAt = now, isNew = !baseline && !isBlocked(it.folderPath, justUnblocked)) }.toList()
        if (fresh.isNotEmpty()) knownMedia.insertAll(fresh)
    }

    private fun mediaChanges() = callbackFlow<Unit> {
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, obs)
        resolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, obs)
        awaitClose { resolver.unregisterContentObserver(obs) }
    }

    @Suppress("DEPRECATION")
    private fun queryVideos(audioSink: MutableList<MediaFile>): List<MediaFile> {
        val out = ArrayList<MediaFile>()
        val projection = arrayOf(VideoMedia._ID, VideoMedia.DISPLAY_NAME, VideoMedia.DURATION, VideoMedia.SIZE, VideoMedia.DATE_MODIFIED, VideoMedia.DATA, VideoMedia.WIDTH, VideoMedia.HEIGHT, VideoMedia.MIME_TYPE)
        resolver.query(VideoMedia.getContentUri("external"), projection, "${VideoMedia.SIZE} > 0", null, "${VideoMedia.DATE_MODIFIED} DESC")?.use { cur ->
            val iId = cur.getColumnIndexOrThrow(VideoMedia._ID); val iName = cur.getColumnIndexOrThrow(VideoMedia.DISPLAY_NAME)
            val iDur = cur.getColumnIndexOrThrow(VideoMedia.DURATION); val iSize = cur.getColumnIndexOrThrow(VideoMedia.SIZE)
            val iDate = cur.getColumnIndexOrThrow(VideoMedia.DATE_MODIFIED); val iData = cur.getColumnIndexOrThrow(VideoMedia.DATA)
            val iW = cur.getColumnIndexOrThrow(VideoMedia.WIDTH); val iH = cur.getColumnIndexOrThrow(VideoMedia.HEIGHT)
            val iMime = cur.getColumnIndexOrThrow(VideoMedia.MIME_TYPE)
            while (cur.moveToNext()) {
                val id = cur.getLong(iId)
                val name = cur.getString(iName) ?: "Video $id"
                val data = cur.getString(iData).orEmpty()
                val ext = SupportedMediaFormats.extensionOf(name)
                if (SupportedMediaFormats.isExcluded(ext)) continue
                if (looksLikeSourceFile(ext, cur.getLong(iSize), cur.getLong(iDur))) continue
                if (ext in SupportedMediaFormats.AUDIO_ONLY_EXTENSIONS) {
                    // .alac (ALAC in an MP4 shell) can be indexed under Video by MediaStore — it is still audio.
                    audioSink += MediaFile(
                        id = id, uri = ContentUris.withAppendedId(VideoMedia.getContentUri("external"), id).toString(),
                        title = name.substringBeforeLast('.'), displayName = name,
                        durationMs = cur.getLong(iDur), sizeBytes = cur.getLong(iSize), dateModifiedSec = cur.getLong(iDate),
                        folderPath = data.substringBeforeLast('/', "Unknown"), isVideo = false, mimeType = cur.getString(iMime).orEmpty(),
                    )
                    continue
                }
                out += MediaFile(
                    id = id, uri = ContentUris.withAppendedId(VideoMedia.getContentUri("external"), id).toString(),
                    title = name.substringBeforeLast('.'), displayName = name,
                    durationMs = cur.getLong(iDur), sizeBytes = cur.getLong(iSize), dateModifiedSec = cur.getLong(iDate),
                    folderPath = data.substringBeforeLast('/', "Unknown"), isVideo = true,
                    width = cur.getInt(iW), height = cur.getInt(iH), mimeType = cur.getString(iMime).orEmpty(),
                )
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun queryAudio(): List<MediaFile> {
        val out = ArrayList<MediaFile>()
        val projection = arrayOf(AudioMedia._ID, AudioMedia.DISPLAY_NAME, AudioMedia.TITLE, AudioMedia.ARTIST, AudioMedia.ALBUM, AudioMedia.ALBUM_ID, AudioMedia.DURATION, AudioMedia.SIZE, AudioMedia.DATE_MODIFIED, AudioMedia.DATA, AudioMedia.MIME_TYPE)
        val selection = "${AudioMedia.IS_RINGTONE}=0 AND ${AudioMedia.IS_NOTIFICATION}=0 AND ${AudioMedia.IS_ALARM}=0 AND ${AudioMedia.DURATION}>=5000 AND ${AudioMedia.SIZE}>0"
        resolver.query(AudioMedia.getContentUri("external"), projection, selection, null, "${AudioMedia.DATE_MODIFIED} DESC")?.use { cur ->
            val iId = cur.getColumnIndexOrThrow(AudioMedia._ID); val iName = cur.getColumnIndexOrThrow(AudioMedia.DISPLAY_NAME)
            val iTitle = cur.getColumnIndexOrThrow(AudioMedia.TITLE); val iArtist = cur.getColumnIndexOrThrow(AudioMedia.ARTIST)
            val iAlbum = cur.getColumnIndexOrThrow(AudioMedia.ALBUM); val iAlbumId = cur.getColumnIndexOrThrow(AudioMedia.ALBUM_ID)
            val iDur = cur.getColumnIndexOrThrow(AudioMedia.DURATION); val iSize = cur.getColumnIndexOrThrow(AudioMedia.SIZE)
            val iDate = cur.getColumnIndexOrThrow(AudioMedia.DATE_MODIFIED); val iData = cur.getColumnIndexOrThrow(AudioMedia.DATA)
            val iMime = cur.getColumnIndexOrThrow(AudioMedia.MIME_TYPE)
            while (cur.moveToNext()) {
                val id = cur.getLong(iId)
                val name = cur.getString(iName) ?: "Track $id"
                if (SupportedMediaFormats.isExcluded(SupportedMediaFormats.extensionOf(name))) continue
                val artist = cur.getString(iArtist).orEmpty().let { if (it == "<unknown>") "" else it }
                val album = cur.getString(iAlbum).orEmpty().let { if (it == "<unknown>") "" else it }
                out += MediaFile(
                    id = id, uri = ContentUris.withAppendedId(AudioMedia.getContentUri("external"), id).toString(),
                    title = cur.getString(iTitle)?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
                    displayName = name, durationMs = cur.getLong(iDur), sizeBytes = cur.getLong(iSize),
                    dateModifiedSec = cur.getLong(iDate), folderPath = cur.getString(iData).orEmpty().substringBeforeLast('/', "Unknown"),
                    isVideo = false, artist = artist, album = album, albumId = cur.getLong(iAlbumId),
                    mimeType = cur.getString(iMime).orEmpty(),
                )
            }
        }
        return out
    }

    // ---------------------------------------------------------------- generic Files collection

    /** ".ts" doubles as TypeScript. A tiny, duration-less one is source code, not an MPEG transport stream. */
    private fun looksLikeSourceFile(ext: String, sizeBytes: Long, durationMs: Long): Boolean =
        ext == "ts" && durationMs <= 0L && sizeBytes < 512L * 1024

    private val probeCache = HashMap<String, Probe>()
    private fun probeCached(uri: Uri, size: Long, date: Long): Probe = probeCache.getOrPut("$uri|$size|$date") { probe(uri) }

    /**
     * Formats MediaStore may keep out of the Video / Audio collections (.ac3 .dts .wv .tta .aiff .caf .ra .rm .mxf .vob
     * .flv .wmv .m2ts …) live in the generic Files collection. We ask only for known media extensions of rows MediaStore did
     * not already classify, which keeps the query cheap.
     * Limit: on Android 11+ scoped storage hides *non-media* Files rows from apps without all-files access (which DHVON
     * deliberately never requests), so anything the system leaves unclassified must be added with "Add folder" — the SAF
     * scanner below understands the same extensions.
     */
    @Suppress("DEPRECATION")
    private fun queryExtraFiles(videos: MutableList<MediaFile>, audios: MutableList<MediaFile>, blocked: Set<String> = emptySet()) {
        val known = HashSet<Long>().apply { videos.forEach { add(it.id) }; audios.forEach { add(it.id) } }
        val exts = SupportedMediaFormats.QUERYABLE_EXTENSIONS
        val nameCol = MediaStore.MediaColumns.DISPLAY_NAME
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStore.Files.FileColumns.MEDIA_TYPE_NONE} AND " +
            "${MediaStore.MediaColumns.SIZE} > 0 AND (" + exts.joinToString(" OR ") { "$nameCol LIKE ?" } + ")"
        val args = Array(exts.size) { "%." + exts[it] }
        val filesUri = MediaStore.Files.getContentUri("external")
        val withDuration = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val projection = buildList {
            add(MediaStore.MediaColumns._ID); add(nameCol); add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.DATE_MODIFIED); add(MediaStore.MediaColumns.DATA); add(MediaStore.MediaColumns.MIME_TYPE)
            if (withDuration) add(MediaStore.MediaColumns.DURATION)
        }.toTypedArray()
        resolver.query(filesUri, projection, selection, args, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { cur ->
            val iId = cur.getColumnIndexOrThrow(MediaStore.MediaColumns._ID); val iName = cur.getColumnIndexOrThrow(nameCol)
            val iSize = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE); val iDate = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val iData = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA); val iMime = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val iDur = if (withDuration) cur.getColumnIndex(MediaStore.MediaColumns.DURATION) else -1
            while (cur.moveToNext()) {
                val id = cur.getLong(iId)
                if (id in known) continue
                val name = cur.getString(iName) ?: continue
                val mime = cur.getString(iMime).orEmpty()
                val kind = SupportedMediaFormats.classify(name, mime) ?: continue
                if (blocked.isNotEmpty() && isBlocked(cur.getString(iData).orEmpty().substringBeforeLast('/', "Unknown"), blocked)) continue   // before the costly probe
                val size = cur.getLong(iSize)
                val date = cur.getLong(iDate)
                val uri = ContentUris.withAppendedId(filesUri, id)
                val rowDuration = if (iDur >= 0 && !cur.isNull(iDur)) cur.getLong(iDur) else 0L
                val meta = if (rowDuration > 0) Probe(rowDuration, 0, 0) else probeCached(uri, size, date)
                if (looksLikeSourceFile(SupportedMediaFormats.extensionOf(name), size, meta.durationMs)) continue
                val file = MediaFile(
                    id = id, uri = uri.toString(), title = name.substringBeforeLast('.'), displayName = name,
                    durationMs = meta.durationMs, sizeBytes = size, dateModifiedSec = date,
                    folderPath = cur.getString(iData).orEmpty().substringBeforeLast('/', "Unknown"),
                    isVideo = kind == MediaKind.VIDEO, width = meta.width, height = meta.height, mimeType = mime,
                )
                if (kind == MediaKind.VIDEO) videos += file else audios += file
            }
        }
    }

    // ---------------------------------------------------------------- SAF fallback

    /** Walks a persisted SAF tree with one projected query per directory (much faster than DocumentFile). */
    private fun scanTree(tree: Uri, videos: MutableList<MediaFile>, audios: MutableList<MediaFile>, blocked: Set<String> = emptySet()) {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootName = rootId.substringAfter(':').ifBlank { "Storage" }
        fun walk(docId: String, path: String, depth: Int) {
            if (depth > 8) return
            if (blocked.isNotEmpty() && isBlocked("saf:$path", blocked)) return      // a blocked folder is not even walked
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            val dirs = ArrayList<Pair<String, String>>()
            resolver.query(children, cols, null, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getString(0); val name = cur.getString(1) ?: continue; val mime = cur.getString(2).orEmpty()
                    when {
                        mime == DocumentsContract.Document.MIME_TYPE_DIR -> dirs += id to name
                        SupportedMediaFormats.classify(name, mime) != null -> {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                            val isVideo = SupportedMediaFormats.classify(name, mime) == MediaKind.VIDEO
                            val meta = probe(docUri)
                            if (looksLikeSourceFile(SupportedMediaFormats.extensionOf(name), cur.getLong(3), meta.durationMs)) continue
                            val f = MediaFile(
                                id = docUri.toString().hashCode().toLong(), uri = docUri.toString(),
                                title = name.substringBeforeLast('.'), displayName = name, durationMs = meta.durationMs,
                                sizeBytes = cur.getLong(3), dateModifiedSec = cur.getLong(4) / 1000, folderPath = "saf:$path",
                                isVideo = isVideo, width = meta.width, height = meta.height, mimeType = mime,
                            )
                            if (isVideo) videos += f else audios += f
                        }
                    }
                }
            }
            dirs.forEach { (id, name) -> walk(id, "$path/$name", depth + 1) }
        }
        walk(rootId, rootName, 0)
    }

    private data class Probe(val durationMs: Long, val width: Int, val height: Int)

    private fun probe(uri: Uri): Probe {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            Probe(
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
            )
        } catch (_: Exception) { Probe(0, 0, 0) } finally { runCatching { r.release() } }
    }

    // ---------------------------------------------------------------- storage + scoped file operations

    fun storageInfo(): StorageInfo = runCatching {
        val st = StatFs(Environment.getExternalStorageDirectory().path)
        StorageInfo(st.totalBytes - st.availableBytes, st.totalBytes)
    }.getOrDefault(StorageInfo(0, 0))

    fun isDocumentUri(uri: Uri): Boolean = runCatching { DocumentsContract.isDocumentUri(context, uri) }.getOrDefault(false)

    private fun hasLegacyWritePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /**
     * Android 11+: one system dialog deletes the whole batch. Android 10: the dialog only unlocks a file, so the caller
     * re-runs this after consent (see onGrantResult) until nothing throws. Android 9 and older: needs the legacy write permission.
     * Files in folders added with "Add folder" are deleted through the document provider (needs the write grant requested
     * since 3.5.0 — folders added earlier only hold a read grant).
     */
    fun requestDelete(uris: List<Uri>): OpResult {
        val docs = uris.filter { DocumentsContract.isDocumentUri(context, it) }
        val docsFailed = docs.count { !runCatching { DocumentsContract.deleteDocument(resolver, it) }.getOrDefault(false) }
        val media = uris.filterNot { it in docs }
        if (media.isEmpty()) {
            return if (docsFailed == 0) OpResult.Done
            else OpResult.Failed("Couldn't delete $docsFailed file(s) from an added folder — remove that folder in Settings → Library and add it again to allow deleting")
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            OpResult.NeedsGrant(MediaStore.createDeleteRequest(resolver, media).intentSender)
        } else try {
            media.forEach { resolver.delete(it, null, null) }
            OpResult.Done
        } catch (e: SecurityException) {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException -> OpResult.NeedsGrant(e.userAction.actionIntent.intentSender)
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyWritePermission() -> OpResult.NeedsStoragePermission
                else -> OpResult.Failed("Android blocked the delete")
            }
        }
    }

    /** After a folder's media is gone, remove the directory too if nothing else is left in it (best effort — scoped storage may refuse). */
    fun removeEmptyFolder(path: String) {
        if (path.isBlank() || path == "Unknown" || path.startsWith("saf:") || path.startsWith("@")) return
        runCatching { java.io.File(path).takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete() }
    }

    /** Rename/move need a write grant (Android 11+). Lower versions don't support these without broad storage access. */
    fun requestWrite(uris: List<Uri>): OpResult =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) OpResult.NeedsGrant(MediaStore.createWriteRequest(resolver, uris).intentSender)
        else OpResult.Failed("Rename and move need Android 11 or newer")

    fun renameGranted(uri: Uri, newName: String): Boolean = runCatching {
        if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.renameDocument(resolver, uri, newName) != null
        else resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }, null, null) > 0
    }.getOrDefault(false)

    fun moveGranted(uris: List<Uri>, relativePath: String): Boolean = runCatching {
        val rel = relativePath.trim().trim('/') + "/"
        uris.all { resolver.update(it, ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, rel) }, null, null) > 0 }
    }.getOrDefault(false)

    companion object {
        fun foldersOf(files: List<MediaFile>): List<MediaFolder> =
            files.groupBy { it.folderPath }.map { (path, items) ->
                val name = path.substringAfterLast('/').ifBlank { path }
                MediaFolder(
                    path = path, name = name, itemCount = items.size, totalBytes = items.sumOf { it.sizeBytes },
                    lastModifiedSec = items.maxOf { it.dateModifiedSec },
                    coverUris = items.filter { it.isVideo }.take(4).map { it.uri },
                    videoCount = items.count { it.isVideo }, audioCount = items.count { !it.isVideo },
                    category = categorize(path, name),
                )
            }.sortedByDescending { it.lastModifiedSec }

        /**
         * The smart "Short Mix": files from 35 seconds up to [maxMinutes], newest first, leaving out camera / screen-capture, system-sound,
         * messaging-app and hidden folders (see [PlaylistMediaFilter]) — voice notes, clips and ringtones don't belong in a playlist.
         * The library itself still lists them. [filter] is "ALL", "AUDIO" or "VIDEO".
         */
        fun shortMix(files: List<MediaFile>, maxMinutes: Int, filter: String): List<MediaFile> {
            val limit = maxMinutes * 60_000L
            return files.filter { f ->
                val kindOk = when (filter) { "AUDIO" -> !f.isVideo; "VIDEO" -> f.isVideo; else -> true }
                kindOk && f.durationMs in PlaylistMediaFilter.MIN_PLAYLIST_DURATION_MS until limit &&
                    PlaylistMediaFilter.isEligibleForAutoPlaylist(f.durationMs, null, f.folderPath)
            }.sortedByDescending { it.dateModifiedSec }
        }

        /**
         * True when [uriOrPath] lies inside one of the [blockedSet] folders. Understands folder paths, file:// URIs, the "saf:" pseudo-paths
         * folders added with "Add folder" are listed under, and document / tree URIs of the external-storage provider (compared by their
         * decoded path). A MediaStore content:// URI carries no path, so those are recognised by [isUriBlocked] instead.
         */
        fun isBlocked(uriOrPath: String, blockedSet: Set<String>): Boolean {
            if (blockedSet.isEmpty() || uriOrPath.isBlank()) return false
            if (uriOrPath in blockedSet) return true
            val forms = pathForms(uriOrPath)
            if (forms.isEmpty()) return false
            return blockedSet.any { entry -> pathForms(entry).any { folder -> forms.any { it.isInside(folder) } } }
        }

        private val PRIMARY_ALIAS = Regex("^/(sdcard|storage/self/primary)(?=/|$)")

        private fun String.isInside(folder: String): Boolean =
            equals(folder, ignoreCase = true) || (length > folder.length && this[folder.length] == '/' && startsWith(folder, ignoreCase = true))

        private fun canonical(path: String): String = path.trimEnd('/').replace(PRIMARY_ALIAS, "/storage/emulated/0")

        private fun pathForms(raw: String): List<String> {
            val s = raw.trim()
            return when {
                s.startsWith("saf:") -> listOf(s.trimEnd('/'))
                s.startsWith("/") -> listOf(canonical(s))
                s.startsWith("file://") -> listOf(canonical(Uri.decode(s.removePrefix("file://"))))
                s.startsWith("content://") -> documentForms(s)
                else -> emptyList()
            }
        }

        /** "…/tree/primary%3AMovies%2FX[/document/…]" → the real path and the "saf:" pseudo-path of the same folder or file. */
        private fun documentForms(s: String): List<String> {
            val uri = Uri.parse(s)
            if (uri.authority != "com.android.externalstorage.documents") return emptyList()
            val seg = uri.pathSegments
            val at = seg.lastIndexOf("document").takeIf { it >= 0 } ?: seg.indexOf("tree").takeIf { it >= 0 } ?: return emptyList()
            val id = seg.getOrNull(at + 1) ?: return emptyList()
            val volume = id.substringBefore(':')
            val rel = id.substringAfter(':', "").trim('/')
            val root = if (volume == "primary") "/storage/emulated/0" else "/storage/$volume"
            return buildList {
                add(if (rel.isEmpty()) root else "$root/$rel")
                if (rel.isNotEmpty()) add("saf:$rel")
            }
        }
    }
}
