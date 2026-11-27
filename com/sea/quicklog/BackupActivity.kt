package com.sea.quicklog

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份与恢复界面 ——
 *  · 立即备份：把当前日志打一份快照（本地 backups/）
 *  · 快照列表：点「恢复」用某份快照覆盖当前数据（恢复前会自动再存一份「恢复前」快照）
 *  · 导出备份文件：把当前数据打包成 zip 存到手机任意位置（重装应用也不怕丢）
 *  · 从文件恢复：选一个之前导出的 zip 恢复回来
 */
class BackupActivity : AppCompatActivity() {

    private lateinit var pal: UiTheme.Palette
    private lateinit var listLayout: LinearLayout
    private lateinit var emptyView: TextView

    private val exportZip = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? -> uri?.let { doExport(it) } }

    private val importZip = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> uri?.let { confirmImport(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        pal = UiTheme.palette(this)
        buildUi()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(20))
            setBackgroundColor(pal.bg)
        }

        root.addView(TextView(this).apply {
            text = "备份与恢复"
            textSize = 22f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
        })

        root.addView(TextView(this).apply {
            text = "每天第一次打开会自动存一份；恢复前也会自动把当前状态再存一份，恢复错了还能退回来。"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, dp(6), 0, dp(10))
        })

        // ---- 操作按钮 ----
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actionRow.addView(toolButton("立即备份") { doSnapshot() },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        actionRow.addView(toolButton("导出备份") { startExport() },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        actionRow.addView(toolButton("从文件恢复") { startImport() },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(actionRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        // ---- 快照列表 ----
        root.addView(TextView(this).apply {
            text = "本地快照"
            textSize = 15f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        })

        emptyView = TextView(this).apply {
            text = "还没有快照，点上面的「立即备份」先存一份"
            textSize = 13f
            setTextColor(pal.textSub)
            setPadding(dp(2), dp(8), dp(2), dp(8))
        }
        listLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@BackupActivity, pal, 16f)
                setColor(pal.surface)
            }
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        card.addView(emptyView)
        card.addView(listLayout)
        root.addView(card)

        val scroller = ScrollView(this).apply {
            addView(root)
            setBackgroundColor(pal.bg)
        }
        setContentView(scroller)

        window.statusBarColor = pal.bg
        WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = true

        refreshList()
    }

    private fun toolButton(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 14f
        minHeight = dp(46)
        UiTheme.styleToolButton(this@BackupActivity, this, pal)
        setOnClickListener { onClick() }
    }

    private fun refreshList() {
        val snaps = BackupManager.list(this)
        listLayout.removeAllViews()
        emptyView.visibility = if (snaps.isEmpty()) View.VISIBLE else View.GONE
        for (f in snaps) {
            listLayout.addView(snapshotRow(f), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }
    }

    private fun snapshotRow(f: File): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@BackupActivity, pal, 12f)
                setColor(UiTheme.withAlpha(pal.accent, 10))
                setStroke(dp(1), pal.border)
            }
            setPadding(dp(12), dp(10), dp(8), dp(10))
        }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = BackupManager.label(f)
            textSize = 14f
            setTextColor(pal.text)
        })
        info.addView(TextView(this).apply {
            text = BackupManager.sizeLabel(f)
            textSize = 12f
            setTextColor(pal.textSub)
        })
        row.addView(info)

        row.addView(Button(this).apply {
            text = "恢复"
            textSize = 13f
            minHeight = dp(42)
            UiTheme.styleToolButton(this@BackupActivity, this, pal)
            setOnClickListener { confirmRestore(f) }
        })
        row.addView(Button(this).apply {
            text = "删除"
            textSize = 13f
            minHeight = dp(42)
            UiTheme.styleToolButton(this@BackupActivity, this, pal)
            setOnClickListener {
                f.delete()
                refreshList()
                toast("已删除该快照")
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        return row
    }

    // ---------- 操作 ----------

    private fun doSnapshot() {
        toast("正在备份…")
        Thread {
            val f = BackupManager.snapshot(this, BackupManager.PREFIX_MANUAL)
            runOnUiThread {
                if (f != null) {
                    refreshList()
                    toast("已备份：${BackupManager.label(f)}")
                } else {
                    toast("备份失败")
                }
            }
        }.start()
    }

    private fun confirmRestore(f: File) {
        AlertDialog.Builder(this)
            .setTitle("用这份备份覆盖当前内容？")
            .setMessage("${BackupManager.label(f)}\n\n当前内容会先自动存成一份「恢复前」快照，万一恢复错了还能再选它退回来。")
            .setPositiveButton("恢复") { _, _ -> doRestore(f) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doRestore(f: File) {
        toast("正在恢复…")
        Thread {
            val ok = BackupManager.restore(this, f)
            runOnUiThread {
                if (ok) {
                    setResult(RESULT_OK, Intent().putExtra("restored", true))
                    refreshList()
                    toast("已恢复")
                    finish()
                } else {
                    toast("恢复失败（文件可能已损坏）")
                }
            }
        }.start()
    }

    private fun startExport() {
        if (!BackupManager.hasData(this)) {
            toast("还没有可备份的内容")
            return
        }
        val name = "个人运行日志-备份-" +
            SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date()) + ".zip"
        exportZip.launch(name)
    }

    private fun doExport(uri: Uri) {
        toast("正在导出…")
        Thread {
            val ok = BackupManager.exportTo(this, uri)
            runOnUiThread { toast(if (ok) "备份文件已保存 ✓" else "导出失败") }
        }.start()
    }

    private fun startImport() {
        importZip.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
    }

    private fun confirmImport(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle("从文件恢复？")
            .setMessage("会用这个备份文件覆盖当前全部内容（日志、标签、图片）。当前内容会先自动存一份「恢复前」快照。")
            .setPositiveButton("恢复") { _, _ -> doImport(uri) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doImport(uri: Uri) {
        toast("正在恢复…")
        Thread {
            // 给个持久读权限，避免个别机型在后台读不到
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) {}
            val ok = BackupManager.restoreFrom(this, uri)
            runOnUiThread {
                if (ok) {
                    setResult(RESULT_OK, Intent().putExtra("restored", true))
                    refreshList()
                    finish()
                } else {
                    toast("恢复失败：这个文件不是有效的备份包")
                }
            }
        }.start()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }
}
