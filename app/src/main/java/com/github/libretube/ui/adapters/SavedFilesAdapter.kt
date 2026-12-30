package com.github.libretube.ui.adapters

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.libretube.R
import com.github.libretube.databinding.ItemSavedFileBinding
import com.github.libretube.db.DatabaseHolder
import com.github.libretube.db.obj.SavedDownload
import com.github.libretube.extensions.formatAsFileSize
import com.github.libretube.extensions.toastFromMainThread
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PrimeTube: adapter for the "Saved files" tab - videos & audio saved as normal
 * files in the user's storage by the "Save to storage" downloader.
 */
class SavedFilesAdapter(
    private val onItemDeleted: ((SavedDownload) -> Unit)? = null
) : ListAdapter<SavedDownload, SavedFilesAdapter.SavedFileViewHolder>(
    DiffCallback
) {
    object DiffCallback : DiffUtil.ItemCallback<SavedDownload>() {
        override fun areItemsTheSame(oldItem: SavedDownload, newItem: SavedDownload) =
            oldItem.videoId == newItem.videoId

        override fun areContentsTheSame(oldItem: SavedDownload, newItem: SavedDownload) =
            oldItem == newItem
    }

    inner class SavedFileViewHolder(
        private val binding: ItemSavedFileBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    openFile(getItem(pos))
                }
            }
            binding.savedShare.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    shareFile(getItem(pos))
                }
            }
            binding.savedDelete.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    deleteFile(getItem(pos))
                }
            }
        }

        fun bind(item: SavedDownload) {
            val isAudio = detectMimeType(item.fileName).startsWith("audio/")
            binding.savedIcon.setImageResource(
                if (isAudio) R.drawable.ic_nav_music else R.drawable.ic_video
            )
            binding.savedTitle.text = item.title
            binding.savedSubtitle.text = listOf(
                item.uploader,
                item.sizeBytes.formatAsFileSize(),
                formatDuration(item.duration),
                item.fileName
            ).filter { it.isNotBlank() }.joinToString("  •  ")
        }

        private fun openFile(item: SavedDownload) {
            val context = binding.root.context
            val mimeType = detectMimeType(item.fileName)
            try {
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(item.uri), mimeType)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                context.toastFromMainThread(R.string.could_not_open_file)
            }
        }

        private fun shareFile(item: SavedDownload) {
            val context = binding.root.context
            val mimeType = detectMimeType(item.fileName)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
                putExtra(Intent.EXTRA_SUBJECT, item.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                context.startActivity(Intent.createChooser(shareIntent, item.title))
            }.onFailure {
                context.toastFromMainThread(R.string.could_not_open_file)
            }
        }

        // PrimeTube: one shared IO scope for file deletes - a fresh scope per
        // call would leak the coroutine (and its UI-update hop) with no owner
        private val deleteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun deleteFile(item: SavedDownload) {
            val context = binding.root.context.applicationContext
            deleteScope.launch {
                runCatching {
                    val uri = Uri.parse(item.uri)
                    when {
                        item.uri.startsWith("content://media/") ->
                            context.contentResolver.delete(uri, null, null)
                        uri.scheme == "file" ->
                            uri.path?.let { File(it).delete() }
                        else ->
                            DocumentsContract.deleteDocument(context.contentResolver, uri)
                    }
                }
                DatabaseHolder.Database.savedDownloadDao().delete(item.videoId)

                withContext(Dispatchers.Main) {
                    submitList(currentList.filterNot { it.videoId == item.videoId })
                    onItemDeleted?.invoke(item)
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SavedFileViewHolder {
        val binding = ItemSavedFileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return SavedFileViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SavedFileViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    private fun detectMimeType(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "m4a" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            "mp3" -> "audio/mpeg"
            "webm" -> "video/webm"
            else -> "video/mp4"
        }
    }

    private fun formatDuration(seconds: Long): String {
        if (seconds <= 0) return ""
        val hours = seconds / 3600
        val min = (seconds % 3600) / 60
        val sec = seconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, min, sec)
        } else {
            String.format(Locale.US, "%02d:%02d", min, sec)
        }
    }
}
