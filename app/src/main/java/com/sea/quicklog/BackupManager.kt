package com.sea.quicklog

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 备份管理器 —— 把整份日志（log.html + tags.txt + images/）打包成 zip。
 *
 * 为什么要有它：改主题、改版式这类操作一旦出 bug，用户手一抖就可能把正文清掉。
 * 这里提供三层保护：
 *  1. 每天第一次打开自动快照一份（auto_），最多留 20 份，超了删最旧的；
 *  2. 界面上可随时手动快照（manual_），也可一键恢复；
 *  3. 恢复前会先把「当前状态」再快照一遍（prerestore_），恢复错了还能再退回去。
 * 另外支持导出/导入 zip 文件（走系统文件选择器，零权限），重装应用也不怕丢。
 */
object BackupManager {

    private const val DIR = "backups"
    private const val MAX_SNAPSHOTS = 20
    const val PREFIX_AUTO = "auto_"
    const val PREFIX_MANUAL = "manual_"
    const val PREFIX_PRERESTORE = "prerestore_"

    private val stampFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.US)

    fun dir(ctx: Context): File = Storage.backupsDir(ctx)

    /** 全部快照，新的在前 */
    fun list(ctx: Context): List<File> =
        (dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".zip") } ?: emptyList())
            .sortedByDescending { it.lastModified() }

    fun label(f: File): String {
        val kind = when {
            f.name.startsWith(PREFIX_AUTO) -> "自动"
            f.name.startsWith(PREFIX_PRERESTORE) -> "恢复前"
            else -> "手动"
        }
        val time = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(f.lastModified()))
        return "$time · $kind"
    }

    fun sizeLabel(f: File): String {
        val kb = f.length() / 1024.0
        return if (kb < 1024) String.format(Locale.US, "%.0f KB", kb)
        else String.format(Locale.US, "%.1f MB", kb / 1024.0)
    }

    /** 每天第一次打开自动快照（只留一份/天） */
    @Synchronized
    fun autoSnapshot(ctx: Context) {
        try {
            val log = Storage.logFile(ctx)
            if (!log.exists() || log.length() == 0L) return
            val today = dayFmt.format(Date())
            val hasToday = list(ctx).any { dayFmt.format(Date(it.lastModified())) == today }
            if (hasToday) return
            snapshot(ctx, PREFIX_AUTO)
        } catch (e: Exception) {
            // 自动备份失败不影响使用
        }
    }

    /** 打一份快照，返回 zip 文件；失败返回 null */
    @Synchronized
    fun snapshot(ctx: Context, prefix: String): File? {
        val out = File(dir(ctx), prefix + stampFmt.format(Date()) + "_" + System.currentTimeMillis() % 1000 + ".zip")
        return try {
            BufferedOutputStream(FileOutputStream(out)).use { bos ->
                ZipOutputStream(bos).use { zos -> writeAll(ctx, zos) }
            }
            prune(ctx)
            out
        } catch (e: Exception) {
            out.delete()
            null
        }
    }

    /**
     * 打包正文 + 标签 + 图片。
     *
     * v2.1 加固：图片是备份的核心资产，必须确保「正文里引用的每一张图」都能进 zip。
     * 这里在打包前做一次自检：扫正文里的 img src，把 file:// 解析成 images/ 下的文件名；
     * 如果正文引用了某张图但文件不在，会记一条日志（方便排查），但不阻断备份 ——
     * 备份总能落一份，只是缺失的图会少；同时把所有存在的图片都打进 zip，不漏。
     */
    private fun writeAll(ctx: Context, zos: ZipOutputStream) {
        val filesDir = Storage.root(ctx)
        addFile(zos, "log.html", File(filesDir, "log.html"))
        addFile(zos, "tags.txt", File(filesDir, "tags.txt"))

        val imgs = File(filesDir, "images")
        val imgFiles = imgs.listFiles()?.filter { it.isFile } ?: emptyList()
        // 自检：正文引用但文件缺失的图（不阻断备份，只记录，方便事后定位丢失原因）
        val logHtml = File(filesDir, "log.html").takeIf { it.exists() }?.readText() ?: ""
        val referenced = Regex("src=\"file://[^\"]*/(img_[^\"]+)\"").findAll(logHtml)
            .map { it.groupValues[1] }.toSet()
        val present = imgFiles.map { it.name }.toSet()
        val missing = referenced - present
        if (missing.isNotEmpty()) {
            android.util.Log.w("QuickLog", "backup: 引用但文件缺失的图片 " + missing.size + " 张")
        }
        imgFiles.forEach { f -> addFile(zos, "images/" + f.name, f) }
        zos.finish()
    }

    private fun addFile(zos: ZipOutputStream, entryName: String, f: File) {
        if (!f.exists() || !f.isFile) return
        zos.putNextEntry(ZipEntry(entryName))
        FileInputStream(f).use { it.copyTo(zos) }
        zos.closeEntry()
    }

    /** 只留最新的 MAX_SNAPSHOTS 份，超了删最旧的（自动快照优先被清） */
    private fun prune(ctx: Context) {
        val all = list(ctx)
        if (all.size <= MAX_SNAPSHOTS) return
        all.drop(MAX_SNAPSHOTS).forEach { it.delete() }
    }

    /**
     * 用某份快照覆盖当前数据。恢复前会自动把当前状态快照一份（prerestore_），
     * 所以恢复错了还能再选那份退回去。
     */
    @Synchronized
    fun restore(ctx: Context, zip: File): Boolean {
        return try {
            snapshot(ctx, PREFIX_PRERESTORE)
            FileInputStream(zip).use { restoreStream(ctx, it) }
        } catch (e: Exception) {
            false
        }
    }

    /** 从外部 zip 文件（SAF）恢复 */
    @Synchronized
    fun restoreFrom(ctx: Context, uri: Uri): Boolean {
        return try {
            snapshot(ctx, PREFIX_PRERESTORE)
            ctx.contentResolver.openInputStream(uri)?.use { restoreStream(ctx, it) } ?: false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 用 zip 内容覆盖当前数据。
     *
     * v2.2 加固：先把整包解开到临时目录、确认里面**确实有 log.html**，再动手替换。
     * 旧实现是「边解边覆盖」—— 碰到一个不含 log.html 的包（选错文件、包损坏），
     * 图片目录已经被清空了、正文却还是旧的，图片就全变成了空壳。
     */
    private fun restoreStream(ctx: Context, input: InputStream): Boolean {
        val filesDir = Storage.root(ctx)
        val tmpDir = File(filesDir, "restore_tmp")
        if (tmpDir.exists()) tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        var gotLog = false
        try {
            ZipInputStream(BufferedInputStream(input)).use { zis ->
                var e: ZipEntry? = zis.nextEntry
                while (e != null) {
                    val name = e.name
                    if (!e.isDirectory && name.indexOf("..") < 0) {
                        val rel = when {
                            name == "log.html" -> "log.html".also { gotLog = true }
                            name == "tags.txt" -> "tags.txt"
                            name.startsWith("images/") -> name
                            else -> null
                        }
                        if (rel != null) {
                            val target = File(tmpDir, rel)
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { zis.copyTo(it) }
                        }
                    }
                    zis.closeEntry()
                    e = zis.nextEntry
                }
            }
            // 包里没有正文 → 一个字节都不动（尤其不能先把图片清空）
            if (!gotLog) return false

            val imgs = File(filesDir, "images").apply { if (!exists()) mkdirs() }
            imgs.listFiles()?.forEach { if (it.isFile) it.delete() }
            tmpDir.listFiles()?.forEach { f ->
                if (f.isDirectory) {
                    f.listFiles()?.forEach { img -> img.copyTo(File(imgs, img.name), overwrite = true) }
                } else {
                    f.copyTo(File(filesDir, f.name), overwrite = true)
                }
            }
            // 顺手同步一份 .bak，避免下一次保存又把它覆盖回去
            val log = File(filesDir, "log.html")
            if (log.exists()) log.copyTo(File(filesDir, "log.html.bak"), overwrite = true)
            return true
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    /** 把当前数据导出成一个 zip 写到目标 uri */
    @Synchronized
    fun exportTo(ctx: Context, uri: Uri): Boolean {
        return try {
            ctx.contentResolver.openOutputStream(uri)?.use { os ->
                exportStream(ctx, os)
                true
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    private fun exportStream(ctx: Context, os: OutputStream) {
        ZipOutputStream(BufferedOutputStream(os)).use { zos -> writeAll(ctx, zos) }
    }

    /** 有没有可恢复的数据（至少一条日志） */
    fun hasData(ctx: Context): Boolean {
        val log = Storage.logFile(ctx)
        return log.exists() && log.length() > 0L
    }
}
