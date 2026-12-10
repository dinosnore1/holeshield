package com.dino.holeshield

import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.function.BiConsumer
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.ToLongFunction
import java.util.zip.GZIPInputStream

/** Reads complete UTF-8 log rows newest first, using fixed-size disk reads. */
class ReverseLogReader @Throws(IOException::class) constructor(path: File) : Closeable {

    fun interface RowWriter<E> {
        @Throws(Exception::class)
        fun write(out: BufferedWriter, entry: E)
    }

    companion object {
        @JvmField
        val RETENTION_MS: Long = Retention.WINDOW_MS

        /** Publish all migrated partitions together; leave the source intact on failure. */
        @JvmStatic
        fun <E> initialize(
            directory: File,
            legacy: File,
            cutoff: Long,
            parse: Function<String, E>,
            timestamp: ToLongFunction<E>,
            partition: Function<E, String>,
            writer: RowWriter<E>,
        ): Boolean {
            if (directory.isDirectory) return true
            if (!legacy.isFile) return directory.mkdirs()
            var stage: File? = null
            try {
                stage = java.nio.file.Files.createTempDirectory(
                    directory.parentFile.toPath(), "query-migration-",
                ).toFile()
                ReverseLogReader(legacy).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val entry = parse.apply(line)
                        if (entry == null || timestamp.applyAsLong(entry) < cutoff) continue
                        BufferedWriter(
                            OutputStreamWriter(
                                FileOutputStream(
                                    File(stage, partition.apply(entry) + ".tsv"),
                                    true,
                                ),
                                StandardCharsets.UTF_8,
                            ),
                        ).use { out -> writer.write(out, entry) }
                    }
                }
                java.nio.file.Files.move(
                    stage.toPath(), directory.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
                legacy.delete()
                return true
            } catch (e: Exception) {
                return false
            } finally {
                val files = stage?.listFiles()
                if (files != null) for (path in files) path.delete()
                stage?.delete()
            }
        }

        @JvmStatic
        fun <E> page(
            files: List<File>,
            offset: Int,
            limit: Int,
            cutoff: Long,
            parse: Function<String, E>,
            timestamp: ToLongFunction<E>,
            filter: Predicate<E>,
        ): MutableList<E> {
            val result = ArrayList<E>()
            if (limit <= 0) return result
            var remaining = offset
            for (path in files) {
                try {
                    ReverseLogReader(path).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            val entry = parse.apply(line)
                            if (entry == null || timestamp.applyAsLong(entry) < cutoff ||
                                !filter.test(entry)
                            ) {
                                continue
                            }
                            if (remaining > 0) {
                                remaining--
                            } else {
                                result.add(entry)
                                if (result.size == limit) return result
                            }
                        }
                    }
                } catch (e: IOException) {
                    // An expired partition can disappear after the snapshot was taken.
                }
            }
            return result
        }

        @JvmStatic
        fun <E> boundary(
            files: List<File>,
            day: String,
            cutoff: Long,
            counterCount: Int,
            parse: Function<String, E>,
            timestamp: ToLongFunction<E>,
            count: BiConsumer<LongArray, E>,
        ): LongArray {
            val totals = LongArray(counterCount)
            for (path in files) {
                if (!path.name.startsWith("$day.")) continue
                try {
                    ReverseLogReader(path).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            val entry = parse.apply(line)
                            if (entry != null && timestamp.applyAsLong(entry) >= cutoff) {
                                count.accept(totals, entry)
                            }
                        }
                    }
                } catch (e: IOException) {
                    // Expired partitions can disappear during a read.
                }
            }
            return totals
        }
    }

    class BoundaryCache {
        private var second: Long = Long.MIN_VALUE
        private var files: List<File>? = null
        private var totals: LongArray? = null

        @Synchronized
        fun <E> get(
            paths: List<File>,
            day: String,
            cutoff: Long,
            index: Int,
            counterCount: Int,
            parse: Function<String, E>,
            timestamp: ToLongFunction<E>,
            count: BiConsumer<LongArray, E>,
        ): Long {
            if (second != cutoff / 1000 || paths != files) {
                totals = boundary(paths, day, cutoff, counterCount, parse, timestamp, count)
                files = paths
                second = cutoff / 1000
            }
            return totals!![index]
        }
    }

    private val file: RandomAccessFile
    private val temporary: File?
    private val block = ByteArray(8192)
    private var row = ByteArray(512)
    private var position: Long = 0
    private var index: Int = 0

    init {
        val temp = if (path.name.endsWith(".gz")) unpack(path) else null
        temporary = temp
        val opened: RandomAccessFile
        try {
            opened = RandomAccessFile(temp ?: path, "r")
        } catch (e: IOException) {
            temp?.delete()
            throw e
        }
        file = opened
        try {
            position = file.length()
            index = 0
            // A concurrent append or interrupted write may leave an incomplete row.
            if (previous() != '\n'.code) {
                var value = previous()
                while (value >= 0 && value != '\n'.code) {
                    value = previous()
                }
            }
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    private fun previous(): Int {
        if (index == 0) {
            if (position == 0L) return -1
            index = minOf(position, block.size.toLong()).toInt()
            position -= index
            file.seek(position)
            file.readFully(block, 0, index)
        }
        index--
        return block[index].toInt() and 255
    }

    @Throws(IOException::class)
    fun readLine(): String? {
        var size = 0
        var value = previous()
        while (value >= 0 && value != '\n'.code) {
            if (size == row.size) row = row.copyOf(row.size * 2)
            row[size++] = value.toByte()
            value = previous()
        }
        if (size == 0 && value < 0) return null
        var i = 0
        var j = size - 1
        while (i < j) {
            val b = row[i]
            row[i] = row[j]
            row[j] = b
            i++
            j--
        }
        return String(row, 0, size, StandardCharsets.UTF_8)
    }

    @Throws(IOException::class)
    override fun close() {
        try {
            file.close()
        } finally {
            temporary?.delete()
        }
    }

    private fun unpack(path: File): File {
        val temporary = File.createTempFile("query-read-", ".tmp", path.parentFile)
        try {
            FileInputStream(path).use { source ->
                GZIPInputStream(source).use { input ->
                    FileOutputStream(temporary).use { out ->
                        val bytes = ByteArray(8192)
                        var n = input.read(bytes)
                        while (n != -1) {
                            out.write(bytes, 0, n)
                            n = input.read(bytes)
                        }
                    }
                }
            }
        } catch (e: IOException) {
            temporary.delete()
            throw e
        }
        return temporary
    }
}
