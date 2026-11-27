package com.sea.quicklog

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 数据存放位置（v2.7）。
 *
 * 原来所有数据都写死在 `filesDir`（应用内部，其它程序够不着，只有导出/备份才能拿出来）。
 * 现在可以在设置里三选一：
 *
 *  · [MODE_INTERNAL]  内部存储 —— 默认，最保险，卸载即清空，任何权限都不用。
 *  · [MODE_APPDATA]   应用外部目录 `Android/data/com.sea.quicklog/files` —— 零权限，
 *                     插数据线能在电脑上直接看到并拷走（卸载同样会删）。
 *  · [MODE_DOWNLOAD]  公共下载目录 `Download/QuickLog` —— 文件真正躺在"外面"，
 *                     文件管理器随手就能重命名/移动/微信发出去；卸载也不删。
 *                     Android 11+ 需要「所有文件访问」授权（本页会给一键跳转），
 *                     Android 10 及以下走传统存储权限。
 *
 * 所有界面/服务都只通过 [root] 取根目录，别处不要再直接摸 `filesDir`——
 * 这样改一处，正文、标签、图片、AI 记忆、备份、拒收留证全部跟着搬家。
 */
object Storage {

    const val KEY_MODE = "storage_mode"

    const val MODE_INTERNAL = "internal"
    const val MODE_APPDATA = "appdata"
    const val MODE_DOWNLOAD = "download"

    /** Download 下自己那层文件夹名，别铺满用户的下载目录 */
    const val DOWNLOAD_SUBDIR = "QuickLog"

    /** 三种模式的人话说明（设置页直接用） */
    val MODES: List<Triple<String, String, String>> = listOf(
        Triple(MODE_INTERNAL, "应用内部（默认）", "最保险，任何权限都不用；卸载后文件一起消失"),
        Triple(MODE_APPDATA, "应用外部文件夹", "不用授权，插数据线在电脑上就能看到并拷走；卸载后消失"),
        Triple(MODE_DOWNLOAD, "下载文件夹 Download/QuickLog", "文件真的在外面，文件管理器能直接移动；卸载不会删")
    )

    /** 缓存：prefs 读得再快，也别在每次存盘时都解析一遍路径 */
    private var cachedMode: String? = null
    private var cachedDir: File? = null
    private var cachedFallback = false

    fun mode(ctx: Context): String =
        UiTheme.prefs(ctx).getString(KEY_MODE, MODE_INTERNAL) ?: MODE_INTERNAL

    fun modeLabel(m: String): String =
        MODES.firstOrNull { it.first == m }?.second ?: "应用内部（默认）"

    /** 只写偏好，不搬数据 —— 真正的切换请走 [migrate] */
    fun setMode(ctx: Context, m: String) {
        UiTheme.prefs(ctx).edit().putString(KEY_MODE, m).apply()
        invalidate()
    }

    fun invalidate() {
        cachedMode = null
        cachedDir = null
        cachedFallback = false
    }

    /** 某个模式对应的目录（不考虑权限，只算路径） */
    fun dirFor(ctx: Context, m: String): File = when (m) {
        MODE_APPDATA -> ctx.getExternalFilesDir(null) ?: ctx.filesDir
        MODE_DOWNLOAD -> File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            DOWNLOAD_SUBDIR
        )
        else -> ctx.filesDir
    }

    /** 当前实际生效的根目录；不可写时自动退回内部存储，绝不把正文写到空气里 */
    fun root(ctx: Context): File {
        val m = mode(ctx)
        cachedDir?.let { if (cachedMode == m) return it }
        val want = dirFor(ctx, m)
        val usable = ensureWritable(want)
        val real = if (usable) want else ctx.filesDir
        cachedMode = m
        cachedDir = real
        cachedFallback = !usable && m != MODE_INTERNAL
        return real
    }

    /** 用户设了外部位置但其实没写权限（或被系统拒绝）—— 界面据此给提示 */
    fun isFallback(ctx: Context): Boolean {
        root(ctx)
        return cachedFallback
    }

    private fun ensureWritable(d: File): Boolean = runCatching {
        if (!d.exists()) d.mkdirs()
        if (!d.isDirectory) return false
        val probe = File(d, ".ql_probe")
        probe.writeText("ok")
        probe.delete()
        true
    }.getOrDefault(false)

    fun canWrite(ctx: Context, m: String): Boolean = ensureWritable(dirFor(ctx, m))

    // ---------- 常用路径：全 App 只从这里拿 ----------

    fun logFile(ctx: Context): File = File(root(ctx), "log.html")
    fun tagsFile(ctx: Context): File = File(root(ctx), "tags.txt")
    fun imagesDir(ctx: Context): File = File(root(ctx), "images").apply { if (!exists()) mkdirs() }
    fun aiDir(ctx: Context): File = File(root(ctx), "ai").apply { if (!exists()) mkdirs() }
    fun backupsDir(ctx: Context): File = File(root(ctx), "backups").apply { if (!exists()) mkdirs() }
    fun rejectedDir(ctx: Context): File = File(root(ctx), "rejected").apply { if (!exists()) mkdirs() }

    /** 临时文件放同一层，原子替换才跨不过文件系统边界 */
    fun tmp(ctx: Context, name: String): File = File(root(ctx), name)

    // ---------- 权限 ----------

    /**
     * 这个模式在当前系统上要不要额外授权。
     * Android 11+ 写公共 Download 必须「所有文件访问」；Android 10 及以下传统存储权限就够。
     */
    fun needsPermission(ctx: Context, m: String): Boolean {
        if (m != MODE_DOWNLOAD) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            !Environment.isExternalStorageManager()
        } else {
            ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    /** 跳系统页去开权限；返回 false 表示这台机器没这个入口 */
    fun openPermissionPage(ctx: Context): Boolean = runCatching {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${ctx.packageName}")
            )
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        true
    }.getOrDefault(false)

    // ---------- 搬家 ----------

    /**
     * 把当前数据整份复制到目标位置，然后切换过去。
     * 老位置的东西一份不动（当场删太危险，用户确认没问题了自己清），
     * 目标里已有同名文件时改名留档而不是覆盖。
     *
     * @return 复制了多少个文件；失败抛异常由调用方 toast。
     */
    fun migrate(ctx: Context, targetMode: String): Int {
        val from = root(ctx)
        val to = dirFor(ctx, targetMode)
        if (!ensureWritable(to)) throw IllegalStateException("目标位置不可写")
        if (from.absolutePath == to.absolutePath) {
            setMode(ctx, targetMode)
            return 0
        }

        var count = 0
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())

        fun copyOne(src: File, dst: File) {
            if (!src.isFile) return
            if (!dst.exists()) {
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
                count++
                return
            }
            // 目标已存在：内容一样就跳过，不一样则按时间戳留档，不覆盖用户现有数据
            val same = runCatching {
                src.length() == dst.length() && src.readBytes().contentEquals(dst.readBytes())
            }.getOrDefault(false)
            if (!same) {
                dst.copyTo(File(dst.parentFile, "${dst.name}.from-外部-$stamp"), overwrite = true)
                src.copyTo(dst, overwrite = true)
                count++
            }
        }

        fun copyDir(srcDir: File, dstDir: File) {
            if (!srcDir.isDirectory) return
            dstDir.mkdirs()
            srcDir.listFiles()?.forEach { f ->
                if (f.isFile) copyOne(f, File(dstDir, f.name))
                else if (f.isDirectory && f.name != "restore_tmp") copyDir(f, File(dstDir, f.name))
            }
        }

        // 主文档、标签 -> 文件；图片/AI/备份/拒收留证 -> 整目录
        copyOne(File(from, "log.html"), File(to, "log.html"))
        copyOne(File(from, "tags.txt"), File(to, "tags.txt"))
        for (name in arrayOf("images", "ai", "backups", "rejected")) {
            copyDir(File(from, name), File(to, name))
        }

        setMode(ctx, targetMode)
        return count
    }
}
