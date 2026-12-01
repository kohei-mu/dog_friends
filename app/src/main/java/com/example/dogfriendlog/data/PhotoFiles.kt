package com.example.dogfriendlog.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest

internal class PhotoFiles(private val context: Context, val root: File = context.filesDir) {
    private val folder get() = File(root, "photos").apply { mkdirs() }
    fun file(photo: Photo) = File(root, photo.relativePath)

    fun store(write: (OutputStream) -> Unit): String {
        val name = "${newId()}.jpg"
        val target = File(folder, name)
        val temp = File.createTempFile("staged-", ".tmp", folder)
        try {
            temp.outputStream().use(write)
            require(temp.renameTo(target)) { "写真を保存できません" }
            return "photos/$name"
        } finally {
            temp.delete()
        }
    }

    fun import(uri: Uri): String {
        val resolver = context.contentResolver
        fun input() = requireNotNull(resolver.openInputStream(uri))
        val orientation = input().use {
            runCatching { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        input().use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 3200) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val original = requireNotNull(input().use { BitmapFactory.decodeStream(it, null, options) })
        val bitmap = try {
            val matrix = Matrix()
            when (orientation) {
                2 -> matrix.setScale(-1f, 1f)
                3 -> matrix.setRotate(180f)
                4 -> matrix.setScale(1f, -1f)
                5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
                6 -> matrix.setRotate(90f)
                7 -> { matrix.setRotate(270f); matrix.postScale(-1f, 1f) }
                8 -> matrix.setRotate(270f)
            }
            val scale = minOf(1f, 1600f / maxOf(original.width, original.height))
            matrix.postScale(scale, scale)
            Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
        } catch (e: Exception) {
            original.recycle()
            throw e
        }
        return try {
            val encoded = File.createTempFile("encode-", ".tmp", folder)
            try {
                encoded.outputStream().use { require(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
                val path = store { stripMetadata(encoded, it) }
                verifyJpeg(File(root, path))
                path
            } finally { encoded.delete() }
        } finally {
            if (bitmap !== original) bitmap.recycle()
            original.recycle()
        }
    }

    fun collect(keep: Set<String>) {
        folder.listFiles().orEmpty().forEach {
            if (it.isFile && "photos/${it.name}" !in keep) it.delete()
        }
    }
}

internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val length = input.read(buffer)
            if (length == -1) break
            digest.update(buffer, 0, length)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun stripMetadata(file: File, output: OutputStream) {
    DataInputStream(file.inputStream().buffered()).use { input ->
        val stream = DataOutputStream(output)
        require(input.readUnsignedShort() == 0xffd8)
        stream.writeShort(0xffd8)
        while (true) {
            val marker = input.readUnsignedShort()
            require(marker ushr 8 == 0xff)
            val size = input.readUnsignedShort()
            require(size >= 2)
            val segment = ByteArray(size - 2).also(input::readFully)
            if (marker !in 0xffe1..0xffef && marker != 0xfffe) {
                stream.writeShort(marker)
                stream.writeShort(size)
                stream.write(segment)
            }
            if (marker == 0xffda) {
                input.copyTo(stream)
                return
            }
        }
    }
}

/** Validate dimensions, reject JPEG APP/COM metadata beyond minimal JFIF, and decode. */
internal fun verifyJpeg(file: File) {
    java.io.DataInputStream(file.inputStream().buffered()).use { input ->
        require(input.readUnsignedShort() == 0xffd8)
        var inScan = false
        var sawScan = false
        while (true) {
            val prefix = input.readUnsignedByte()
            if (prefix != 0xff) {
                require(inScan)
                continue
            }
            var marker = input.readUnsignedByte()
            while (marker == 0xff) marker = input.readUnsignedByte()
            if (inScan && (marker == 0 || marker in 0xd0..0xd7)) continue
            inScan = false
            if (marker == 0xd9) {
                require(sawScan && input.read() == -1)
                break
            }
            require(marker in setOf(0xc0, 0xc1, 0xc2, 0xc4, 0xda, 0xdb, 0xdd, 0xe0)) { "Unsupported JPEG marker: ${marker.toString(16)}" }
            val size = input.readUnsignedShort() - 2
            require(size >= 0)
            if (marker == 0xe0) {
                require(size == 14)
                val jfif = ByteArray(size).also(input::readFully)
                require(jfif.copyOf(5).contentEquals(byteArrayOf(74, 70, 73, 70, 0)) && jfif[12] == 0.toByte() && jfif[13] == 0.toByte())
            } else {
                var remaining = size
                while (remaining > 0) {
                    val skipped = input.skipBytes(remaining)
                    require(skipped > 0)
                    remaining -= skipped
                }
            }
            if (marker == 0xda) { inScan = true; sawScan = true }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    require(bounds.outWidth in 1..1600 && bounds.outHeight in 1..1600)
    requireNotNull(BitmapFactory.decodeFile(file.path)).recycle()
}
