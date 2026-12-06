package com.home.findit

import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import com.google.zxing.integration.android.IntentIntegrator
import com.google.zxing.integration.android.IntentResult
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.HashMap
import java.util.LinkedHashMap
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 「放哪了」主界面 v2.0
 * 最近 / 按位置 / 统计 / 同步 四个页签；语音输入；拍照；备份导入导出；移动历史；分享；大图查看；局域网双设备同步
 */
class MainActivity : FragmentActivity() {

    private enum class Tab { RECENT, GROUP, STATS, SYNC }

    private lateinit var db: ItemDb

    private lateinit var listView: ListView
    private lateinit var nameInput: EditText
    private lateinit var locationInput: EditText
    private lateinit var searchInput: EditText
    private lateinit var photoPreview: ImageView
    private lateinit var chipsContainer: LinearLayout
    private lateinit var countText: TextView
    private lateinit var emptyView: TextView
    private lateinit var statsView: android.widget.ScrollView
    private lateinit var statsContent: LinearLayout
    private lateinit var syncView: android.widget.ScrollView

    private lateinit var tabRecent: Button
    private lateinit var tabGroup: Button
    private lateinit var tabStats: Button
    private lateinit var tabSync: Button

    // 同步页控件
    private lateinit var syncDeviceName: EditText
    private lateinit var btnHostToggle: Button
    private lateinit var hostInfoText: TextView
    private lateinit var qrImage: ImageView
    private lateinit var hostInput: EditText
    private lateinit var pinInput: EditText
    private lateinit var btnSyncNow: Button
    private lateinit var syncStatusText: TextView

    private var items: List<Item> = emptyList()
    private var selectedTab = Tab.RECENT

    private var pendingPhotoPath: String? = null
    private var pendingPhotoFile: File? = null
    private var editingId: Long? = null
    private var editPhotoView: ImageView? = null
    private var editDeleteBtn: Button? = null
    private var editingNewPhoto: String? = null // 编辑对话框内新拍/新选的照片（点保存才落库）
    private var editingRemovePhoto = false // 编辑对话框标记：删除原照片
    private var pendingAfterPermission: (() -> Unit)? = null
    private lateinit var btnRemovePreview: ImageButton
    private var voiceTarget: EditText? = null
    private var previewingThumb: Bitmap? = null

    // ---------- 应用锁状态 ----------
    private var unlocked = false
    private var lockOverlay: View? = null
    private var backgroundAt = 0L // 上次离开前台的时刻（elapsedRealtime）
    private var externalFlow = 0 // 正在外部界面（相机/图库/语音/扫码/导入）中，返回时不锁屏
    private var wrongAttempts = 0
    private var lockCooldownUntil = 0L
    private val trackedDialogs = ArrayList<Dialog>()

    private var appResumed = false
    private val syncHandler = Handler(Looper.getMainLooper())
    private val syncRunnable = object : Runnable {
        override fun run() {
            if (appResumed && SyncPrefs.hostUrl(this@MainActivity) != null) {
                SyncEngine.doSync(this@MainActivity, db) { outcome ->
                    if (outcome.ok) updateSyncStatus(outcome.message)
                }
            }
            syncHandler.postDelayed(this, 30_000)
        }
    }

    companion object {
        private const val REQ_CAMERA = 1001
        private const val REQ_SPEECH = 1002
        private const val REQ_IMPORT = 1003
        private const val REQ_NOTIF = 1004
        private const val REQ_GALLERY = 1005
        private const val REQ_CAMERA_PERM = 1006
        private const val AUTHORITY = "com.home.findit.fileprovider"
        private const val SYNC_PORT = 8888

        // 应用锁：离开前台超过该时长，回来需重新解锁（短时间切走不打断）
        private const val LOCK_GRACE_MS = 30_000L
        private const val MAX_ATTEMPTS = 5
        private const val LOCK_COOLDOWN_MS = 30_000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        db = ItemDb(this)
        listView = findViewById(R.id.list)
        nameInput = findViewById(R.id.inputName)
        locationInput = findViewById(R.id.inputLocation)
        searchInput = findViewById(R.id.inputSearch)
        photoPreview = findViewById(R.id.photoPreview)
        chipsContainer = findViewById(R.id.chipsContainer)
        countText = findViewById(R.id.countText)
        emptyView = findViewById(R.id.emptyView)
        statsView = findViewById(R.id.statsView)
        statsContent = findViewById(R.id.statsContent)
        syncView = findViewById(R.id.syncView)
        tabRecent = findViewById(R.id.tabRecent)
        tabGroup = findViewById(R.id.tabGroup)
        tabStats = findViewById(R.id.tabStats)
        tabSync = findViewById(R.id.tabSync)
        syncDeviceName = findViewById(R.id.syncDeviceName)
        btnHostToggle = findViewById(R.id.btnHostToggle)
        hostInfoText = findViewById(R.id.hostInfoText)
        qrImage = findViewById(R.id.qrImage)
        hostInput = findViewById(R.id.hostInput)
        pinInput = findViewById(R.id.pinInput)
        btnSyncNow = findViewById(R.id.btnSyncNow)
        syncStatusText = findViewById(R.id.syncStatusText)

        findViewById<Button>(R.id.btnCamera).setOnClickListener { startCamera() }
        findViewById<Button>(R.id.btnGallery).setOnClickListener { startGallery() }
        findViewById<Button>(R.id.btnSave).setOnClickListener { onSave() }
        findViewById<ImageButton>(R.id.micName).setOnClickListener { startVoice(nameInput) }
        findViewById<ImageButton>(R.id.micLoc).setOnClickListener { startVoice(locationInput) }
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { showMenu(it) }

        photoPreview.setOnClickListener { startCamera() }
        btnRemovePreview = findViewById(R.id.btnRemovePreview)
        btnRemovePreview.setOnClickListener { clearPendingPhoto() }

        // 相机权限：首次打开即请求一次（zxing 扫码库把 CAMERA 权限带进了 manifest，
        // 不动态授权则拍照/扫码在 Android 6+ 上不可用，只能去设置里手动开）
        requestCameraIfFirstOpen()

        tabRecent.setOnClickListener { setTab(Tab.RECENT) }
        tabGroup.setOnClickListener { setTab(Tab.GROUP) }
        tabStats.setOnClickListener { setTab(Tab.STATS) }
        tabSync.setOnClickListener { setTab(Tab.SYNC) }

        // 同步页
        syncDeviceName.setText(SyncPrefs.deviceName(this))
        findViewById<Button>(R.id.btnSaveDeviceName).setOnClickListener {
            val n = syncDeviceName.text.toString().trim()
            if (n.isEmpty()) {
                toast("设备名不能为空")
            } else {
                SyncPrefs.setDeviceName(this, n)
                toast("设备名已保存：$n")
            }
        }
        btnHostToggle.setOnClickListener { toggleHost() }
        findViewById<Button>(R.id.btnScanQr).setOnClickListener { scanQr() }
        findViewById<Button>(R.id.btnConnect).setOnClickListener { connectHost() }
        btnSyncNow.setOnClickListener { doSyncWithFeedback("正在同步…") }

        buildChips()
        setupSearch()
        setTab(Tab.RECENT)
    }

    override fun onResume() {
        super.onResume()
        appResumed = true
        updateHostUi() // 反映前台服务实际运行状态
        syncHandler.postDelayed(syncRunnable, 30_000)
        maybeLockScreen()
    }

    override fun onPause() {
        super.onPause()
        appResumed = false
        syncHandler.removeCallbacks(syncRunnable)
    }

    override fun onStop() {
        super.onStop()
        // 离开前台即视为锁定；回来时按离开时长决定是否弹锁屏
        if (AppLock.isEnabled(this)) {
            unlocked = false
            backgroundAt = SystemClock.elapsedRealtime()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 锁屏状态下禁止返回键绕过
        if (lockOverlay != null) return
        super.onBackPressed()
    }

    override fun onDestroy() {
        super.onDestroy()
        syncHandler.removeCallbacks(syncRunnable)
        // 注意：不在这里停止主机——主机由 SyncHostService 前台服务持有，
        // 退出界面后继续在后台运行，用户可在同步页或通知栏停止。
    }

    // ---------- 页签 ----------

    private fun setTab(tab: Tab) {
        selectedTab = tab
        tabRecent.isSelected = tab == Tab.RECENT
        tabGroup.isSelected = tab == Tab.GROUP
        tabStats.isSelected = tab == Tab.STATS
        tabSync.isSelected = tab == Tab.SYNC
        refresh()
    }

    // ---------- 常用位置（自定义） ----------

    private fun buildChips() {
        chipsContainer.removeAllViews()
        for (loc in db.getLocations()) {
            chipsContainer.addView(makeChip(loc))
        }
        val plus = TextView(this).apply {
            text = "+ 添加"
            setTextSize(13f)
            setTextColor(getColor(R.color.chip_text))
            setBackgroundResource(R.drawable.bg_chip_dashed)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            isClickable = true
            isFocusable = true
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        plus.layoutParams = lp
        plus.setOnClickListener { addLocationDialog() }
        chipsContainer.addView(plus)
    }

    private fun makeChip(loc: String): TextView {
        val chip = TextView(this).apply {
            text = loc
            setTextSize(13f)
            setTextColor(getColor(R.color.chip_text))
            setBackgroundResource(R.drawable.bg_chip)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            isClickable = true
            isFocusable = true
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(0, 0, dp(8), 0)
        chip.layoutParams = lp
        chip.setOnClickListener {
            locationInput.setText(loc)
            locationInput.setSelection(loc.length)
        }
        chip.setOnLongClickListener {
            manageLocationDialog(loc)
            true
        }
        return chip
    }

    private fun addLocationDialog() {
        val input = EditText(this).apply {
            hint = "新位置名称，如：车里、公司抽屉"
            setTextSize(14f)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("添加常用位置")
                .setView(input)
                .setPositiveButton("添加") { _, _ ->
                    val n = input.text.toString().trim()
                    when {
                        n.isEmpty() -> toast("名称不能为空")
                        !db.addLocation(n) -> toast("该位置已存在")
                        else -> {
                            buildChips()
                            toast("已添加「$n」，点它即可填入位置")
                        }
                    }
                }
                .setNegativeButton("取消", null)
        )
    }

    private fun manageLocationDialog(loc: String) {
        val opts = arrayOf("重命名", "删除")
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("「$loc」")
                .setItems(opts) { _, which ->
                    when (which) {
                        0 -> renameLocationDialog(loc)
                        1 -> confirmDeleteLocation(loc)
                    }
                }
        )
    }

    private fun renameLocationDialog(old: String) {
        val input = EditText(this).apply {
            setText(old)
            setTextSize(14f)
            setSelection(old.length)
        }
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("重命名位置")
                .setView(input)
                .setPositiveButton("保存") { _, _ ->
                    val n = input.text.toString().trim()
                    if (n.isEmpty()) {
                        toast("名称不能为空")
                    } else {
                        db.renameLocation(old, n)
                        buildChips()
                        refresh()
                        toast("已重命名为「$n」")
                    }
                }
                .setNegativeButton("取消", null)
        )
    }

    private fun confirmDeleteLocation(loc: String) {
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("删除位置")
                .setMessage("从常用位置中删除「$loc」？（已有记录不受影响）")
                .setPositiveButton("删除") { _, _ ->
                    db.deleteLocation(loc)
                    buildChips()
                    toast("已删除")
                }
                .setNegativeButton("取消", null)
        )
    }

    // ---------- 搜索 ----------

    private fun setupSearch() {
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refresh()
            }
        })
    }

    // ---------- 数据刷新 ----------

    private fun refresh() {
        val q = searchInput.text.toString().trim()
        items = if (q.isEmpty()) db.queryAll() else db.search(q)

        val showList = selectedTab == Tab.RECENT || selectedTab == Tab.GROUP
        listView.visibility = if (showList) View.VISIBLE else View.GONE
        statsView.visibility = if (selectedTab == Tab.STATS) View.VISIBLE else View.GONE
        syncView.visibility = if (selectedTab == Tab.SYNC) View.VISIBLE else View.GONE

        when (selectedTab) {
            Tab.RECENT -> {
                listView.adapter = ItemsAdapter(
                    this, items, ::openEditDialog, ::confirmDelete, ::shareItem, ::showItemPhoto
                )
                countText.text = if (q.isEmpty()) "共 ${items.size} 件" else "搜索「$q」：${items.size} 条"
                emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
            Tab.GROUP -> {
                val rows = buildGroupedRows(items)
                listView.adapter = GroupedAdapter(
                    this, rows, ::openEditDialog, ::confirmDelete, ::shareItem, ::showItemPhoto
                )
                val groupCount = rows.count { it is ListRow.Header }
                countText.text = if (q.isEmpty()) "$groupCount 个位置 · ${items.size} 件" else "搜索「$q」：${items.size} 条"
                emptyView.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            }
            Tab.STATS -> {
                buildStats(items)
                emptyView.visibility = View.GONE
                countText.text = "统计"
            }
            Tab.SYNC -> {
                emptyView.visibility = View.GONE
                countText.text = "多设备同步"
            }
        }
    }

    // ---------- 分组浏览 ----------

    private fun buildGroupedRows(items: List<Item>): List<ListRow> {
        val groups = LinkedHashMap<String, MutableList<Item>>()
        for (it in items) {
            val k = if (it.location.isBlank()) "（未记录位置）" else it.location
            groups.getOrPut(k) { mutableListOf() }.add(it)
        }
        val rows = ArrayList<ListRow>()
        groups.entries
            .sortedWith(compareByDescending<Map.Entry<String, MutableList<Item>>> { it.value.size }.thenBy { it.key })
            .forEach { (loc, list) ->
                rows.add(ListRow.Header(loc, list.size))
                rows.addAll(list.sortedByDescending { it.createdAt }.map { ListRow.Entry(it) })
            }
        return rows
    }

    // ---------- 统计图表 ----------

    private fun buildStats(items: List<Item>) {
        statsContent.removeAllViews()
        val map = LinkedHashMap<String, Int>()
        for (it in items) {
            val k = if (it.location.isBlank()) "（未记录位置）" else it.location
            map[k] = (map[k] ?: 0) + 1
        }
        if (map.isEmpty()) {
            statsContent.addView(
                TextView(this).apply {
                    text = "暂无数据"
                    setTextColor(getColor(R.color.text_secondary))
                    gravity = Gravity.CENTER
                    setPadding(0, dp(40), 0, 0)
                }
            )
            return
        }
        val sorted = map.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        val maxCount = sorted.maxOf { it.value }

        statsContent.addView(
            TextView(this).apply {
                text = "共 ${items.size} 件物品，分散在 ${sorted.size} 个位置"
                setTextColor(getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(0, 0, 0, dp(10))
            }
        )

        for ((loc, count) in sorted) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            val name = TextView(this).apply {
                text = loc
                textSize = 14f
                setTextColor(getColor(R.color.text_primary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val countTv = TextView(this).apply {
                text = "$count"
                textSize = 13f
                setTextColor(getColor(R.color.primary))
                minWidth = dp(30)
                gravity = Gravity.END
            }
            val track = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundResource(R.drawable.bg_preview)
            }
            val bar = View(this).apply {
                setBackgroundColor(getColor(R.color.primary))
            }
            val trackLp = LinearLayout.LayoutParams(0, dp(10), (maxCount + 1).toFloat())
            val barLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, count.toFloat())
            track.layoutParams = trackLp
            track.addView(bar, barLp)

            row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(countTv)
            row.addView(
                track,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
                    .apply { leftMargin = dp(10) }
            )
            statsContent.addView(row)
        }
    }

    // ---------- 保存 ----------

    private fun onSave() {
        val n = nameInput.text.toString().trim()
        val l = locationInput.text.toString().trim()
        if (n.isEmpty()) {
            toast("请输入物品名称")
            return
        }
        if (l.isEmpty()) {
            toast("请输入存放位置")
            return
        }
        db.insert(n, l, pendingPhotoPath)
        toast("已记录：$n → $l")
        nameInput.text.clear()
        locationInput.text.clear()
        clearPendingPhoto()
        refresh()
        hideKeyboard()
    }

    private fun clearPendingPhoto() {
        pendingPhotoPath = null
        pendingPhotoFile?.delete()
        pendingPhotoFile = null
        previewingThumb?.recycle()
        previewingThumb = null
        photoPreview.setImageDrawable(null)
        photoPreview.visibility = View.GONE
        btnRemovePreview.visibility = View.GONE
    }

    // ---------- 相机权限 ----------

    private fun requestCameraIfFirstOpen() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("camera_perm_asked", false)) return
        prefs.edit().putBoolean("camera_perm_asked", true).apply()
        requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQ_CAMERA_PERM)
    }

    /** 拍照/扫码前确保相机权限；未授权先弹系统请求，授权后自动继续原操作 */
    private fun ensureCameraPermission(then: () -> Unit) {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            then()
        } else {
            pendingAfterPermission = then
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQ_CAMERA_PERM)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA_PERM) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (ok) {
                pendingAfterPermission?.invoke()
            } else if (pendingAfterPermission != null) {
                toast("需要相机权限才能拍照/扫码，可在系统设置中开启")
            }
            pendingAfterPermission = null
        }
    }

    // ---------- 拍照 / 图库 ----------

    private fun startCamera() = ensureCameraPermission { launchCamera() }

    private fun launchCamera() {
        try {
            pendingPhotoFile?.delete()
            val file = File(cacheDir, "cam_${System.currentTimeMillis()}.jpg")
            val uri: Uri = FileProvider.getUriForFile(this, AUTHORITY, file)
            pendingPhotoFile = file
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
            intent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            externalFlow++
            startActivityForResult(intent, REQ_CAMERA)
        } catch (e: Exception) {
            toast("无法打开相机：${e.message}")
        }
    }

    /** 从系统图库选图（系统选择器，无需存储权限） */
    private fun startGallery() {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            externalFlow++
            startActivityForResult(Intent.createChooser(intent, "从图库选择照片"), REQ_GALLERY)
        } catch (e: Exception) {
            toast("无法打开图库：${e.message}")
        }
    }

    // ---------- 语音输入 ----------

    private fun startVoice(target: EditText) {
        voiceTarget = target
        val prompt = if (target === nameInput) "请说出物品名称" else "请说出存放位置"
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }
        try {
            externalFlow++
            startActivityForResult(intent, REQ_SPEECH)
        } catch (e: ActivityNotFoundException) {
            voiceTarget = null
            toast("设备不支持语音识别")
        }
    }

    // ---------- 备份 ----------

    private fun showMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "导出备份")
        pm.menu.add(0, 2, 0, "导入备份")
        pm.menu.add(0, 3, 1, if (AppLock.isEnabled(this)) "应用锁：已开启" else "应用锁：未开启")
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> exportBackup()
                2 -> importBackup()
                3 -> showAppLockSettings()
            }
            true
        }
        pm.show()
    }

    private fun exportBackup() {
        try {
            val dir = File(cacheDir, "backup").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            val zipFile = File(dir, "findit_backup_$stamp.zip")
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                zos.putNextEntry(ZipEntry("findit.json"))
                zos.write(buildBackupJson().toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                val photosDir = File(filesDir, "photos")
                if (photosDir.exists()) {
                    photosDir.listFiles()?.forEach { f ->
                        if (f.isFile) {
                            zos.putNextEntry(ZipEntry("photos/${f.name}"))
                            FileInputStream(f).use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                }
            }
            val uri = FileProvider.getUriForFile(this, AUTHORITY, zipFile)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "保存备份到…"))
        } catch (e: Exception) {
            toast("导出失败：${e.message}")
        }
    }

    private fun buildBackupJson(): JSONObject {
        val root = JSONObject()
        root.put("app", "FindIt")
        root.put("schema", 1)
        root.put("exported_at", System.currentTimeMillis())
        val locArr = org.json.JSONArray()
        db.getLocations().forEach { locArr.put(it) }
        root.put("locations", locArr)
        val itemsArr = org.json.JSONArray()
        for (it in db.queryAll()) {
            val o = JSONObject()
            o.put("name", it.name)
            o.put("location", it.location)
            o.put("photo", it.photo?.substringAfterLast('/'))
            o.put("created_at", it.createdAt)
            val movesArr = org.json.JSONArray()
            for (m in db.getMoves(it.id)) {
                val mo = JSONObject()
                mo.put("location", m.location)
                mo.put("moved_at", m.movedAt)
                movesArr.put(mo)
            }
            o.put("moves", movesArr)
            itemsArr.put(o)
        }
        root.put("items", itemsArr)
        return root
    }

    private fun importBackup() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            externalFlow++
            startActivityForResult(Intent.createChooser(intent, "选择备份文件"), REQ_IMPORT)
        } catch (e: Exception) {
            toast("无法打开文件选择器")
        }
    }

    private fun onImportPicked(uri: Uri) {
        try {
            val dir = File(cacheDir, "backup").apply { mkdirs() }
            val tmp = File(dir, "import_${System.currentTimeMillis()}.zip")
            val input = contentResolver.openInputStream(uri)
            if (input == null) {
                toast("无法读取文件")
                return
            }
            input.use { i -> FileOutputStream(tmp).use { i.copyTo(it) } }
            showTracked(
                AlertDialog.Builder(this)
                    .setTitle("导入备份")
                    .setMessage("导入将覆盖当前全部记录，确定继续吗？")
                    .setPositiveButton("导入") { _, _ ->
                        if (restoreBackup(tmp)) {
                            buildChips()
                            refresh()
                            toast("导入成功")
                        } else {
                            toast("导入失败：文件格式不正确")
                        }
                    }
                    .setNegativeButton("取消", null)
            )
        } catch (e: Exception) {
            toast("导入失败：${e.message}")
        }
    }

    private fun restoreBackup(zipFile: File): Boolean {
        return try {
            val photosDir = File(filesDir, "photos").apply { mkdirs() }
            photosDir.listFiles()?.forEach { it.delete() }
            val photoMap = HashMap<String, File>()
            var jsonStr: String? = null
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    when {
                        e.name == "findit.json" ->
                            jsonStr = zis.readBytes().toString(Charsets.UTF_8)
                        e.name.startsWith("photos/") && !e.isDirectory -> {
                            val base = e.name.removePrefix("photos/")
                            val dest = File(photosDir, base)
                            FileOutputStream(dest).use { zis.copyTo(it) }
                            photoMap[base] = dest
                        }
                    }
                    zis.closeEntry()
                    e = zis.nextEntry
                }
            }
            val json = jsonStr?.let { JSONObject(it) } ?: return false
            if (json.optString("app") != "FindIt") return false
            db.replaceAllFromBackup(json, photoMap)
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---------- 分享 ----------

    private fun shareItem(item: Item) {
        val text = buildString {
            append("【${item.name}】放在「${if (item.location.isBlank()) "未记录" else item.location}」\n")
            append("存放时间：${formatTime(item.createdAt)}")
        }
        try {
            val photoFile = PhotoFiles.resolve(this, item.photo)
            val intent = if (photoFile != null && photoFile.exists()) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this@MainActivity, AUTHORITY, photoFile))
                    putExtra(Intent.EXTRA_TEXT, text)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
            }
            startActivity(Intent.createChooser(intent, "分享「${item.name}」"))
        } catch (e: Exception) {
            toast("分享失败：${e.message}")
        }
    }

    // ---------- 大图查看 ----------

    private fun showItemPhoto(item: Item) {
        val file = PhotoFiles.resolve(this, item.photo)
        if (file == null || !file.exists()) {
            toast("该记录没有照片")
            return
        }
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            setOnClickListener { dialog.dismiss() }
        }
        val bmp = PhotoUtils.loadFull(file.absolutePath)
        if (bmp != null) img.setImageBitmap(bmp)
        dialog.setContentView(img)
        trackDialog(dialog)
        dialog.show()
    }

    // ---------- 编辑 / 删除 ----------

    private fun openEditDialog(item: Item) {
        editingId = item.id
        editingNewPhoto = null
        editingRemovePhoto = false
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_edit, null)
        val name = view.findViewById<EditText>(R.id.dlgName)
        val loc = view.findViewById<EditText>(R.id.dlgLocation)
        val photo = view.findViewById<ImageView>(R.id.dlgPhoto)
        val retake = view.findViewById<Button>(R.id.dlgRetake)
        val gallery = view.findViewById<Button>(R.id.dlgGallery)
        val deletePhoto = view.findViewById<Button>(R.id.dlgDeletePhoto)
        val history = view.findViewById<TextView>(R.id.dlgHistory)
        editPhotoView = photo
        editDeleteBtn = deletePhoto

        name.setText(item.name)
        loc.setText(item.location)
        val originalPhoto = item.photo

        // 对话框内"当前将保存的照片"：原照片 / 新拍新选 / 已删除，随操作刷新预览
        fun refreshDialogPhoto() {
            val cur: String? = when {
                editingRemovePhoto -> null
                editingNewPhoto != null -> editingNewPhoto
                else -> originalPhoto
            }
            val f = PhotoFiles.resolve(this, cur)
            if (cur != null && f != null && f.exists()) {
                val bmp = PhotoUtils.loadThumb(f.absolutePath, 128)
                if (bmp != null) photo.setImageBitmap(bmp) else photo.setImageResource(R.drawable.ic_placeholder)
            } else {
                photo.setImageResource(R.drawable.ic_placeholder)
            }
            deletePhoto.visibility = if (cur != null) View.VISIBLE else View.GONE
        }
        refreshDialogPhoto()
        // 有照片才是"重拍"，无照片显示"拍照"
        retake.text = getString(if (originalPhoto == null) R.string.btn_camera else R.string.btn_retake)

        val moves = db.getMoves(item.id)
        if (moves.isNotEmpty()) {
            val sb = StringBuilder("位置历史：\n")
            for ((i, m) in moves.withIndex()) {
                if (i >= 8) break
                sb.append("· ${formatTime(m.movedAt)}  ${m.location}\n")
            }
            history.text = sb.toString().trimEnd()
            history.visibility = View.VISIBLE
        }

        var applied = false
        val dialog = AlertDialog.Builder(this)
            .setTitle("编辑记录")
            .setView(view)
            .setPositiveButton("保存") { _, _ ->
                val n = name.text.toString().trim()
                val l = loc.text.toString().trim()
                if (n.isEmpty()) {
                    toast("物品名称不能为空")
                } else {
                    val finalPhoto: String? = when {
                        editingRemovePhoto -> null
                        editingNewPhoto != null -> editingNewPhoto
                        else -> originalPhoto
                    }
                    if (l != item.location) db.addMove(item.id, l)
                    db.update(item.id, n, l, finalPhoto)
                    // 照片被替换/删除时清掉旧文件
                    if (originalPhoto != null && finalPhoto != originalPhoto) {
                        PhotoFiles.resolve(this, originalPhoto)?.delete()
                    }
                    applied = true
                    refresh()
                    toast("已保存")
                }
            }
            .setNegativeButton("取消", null)
            .create()

        retake.setOnClickListener { startCamera() }
        gallery.setOnClickListener { startGallery() }
        deletePhoto.setOnClickListener {
            // 先清掉本次新拍/新选（未落库）的文件，再标记删除原照片
            editingNewPhoto?.let { PhotoFiles.resolve(this, it)?.delete() }
            editingNewPhoto = null
            editingRemovePhoto = true
            refreshDialogPhoto()
        }
        trackedDialogs.add(dialog)
        dialog.setOnDismissListener {
            trackedDialogs.remove(dialog)
            // 取消关闭：丢弃暂存的新照片文件，避免产生孤儿文件
            if (!applied) {
                editingNewPhoto?.let { PhotoFiles.resolve(this, it)?.delete() }
            }
            editingId = null
            editingNewPhoto = null
            editingRemovePhoto = false
            editPhotoView = null
            editDeleteBtn = null
        }
        dialog.show()
    }

    private fun confirmDelete(item: Item) {
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("删除记录")
            .setMessage("确定删除「${item.name}」吗？\n（已同步到其他设备的话，下次同步也会一并删除）")
            .setPositiveButton("删除") { _, _ ->
                db.delete(item.id)
                refresh()
                toast("已删除")
            }
            .setNegativeButton("取消", null)
        )
    }

    // ---------- 同步（主机/客户端） ----------

    private fun toggleHost() {
        if (HostRuntime.isRunning) {
            stopService(Intent(this, SyncHostService::class.java))
            toast("主机已关闭")
            updateHostUi(false) // 服务 onDestroy 异步清状态，先按关闭显示，onResume 会再对账
        } else {
            // Android 13+ 先请求通知权限（拒绝也不影响服务运行，只是通知不显示）
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            }
            val pin = (1000..9999).random().toString()
            HostRuntime.pin = pin
            val intent = Intent(this, SyncHostService::class.java).putExtra("pin", pin)
            ContextCompat.startForegroundService(this, intent)
            toast("主机已开启，让另一台设备扫码连接")
            updateHostUi(true) // 服务 onStartCommand 异步启动，先按开启显示，onResume 会再对账
        }
    }

    /** 依据 HostRuntime（前台服务实际状态）刷新同步页主机区块；force 用于开关瞬间的即时反馈 */
    private fun updateHostUi(force: Boolean? = null) {
        val on = force ?: HostRuntime.isRunning
        btnHostToggle.text = getString(if (on) R.string.sync_host_stop else R.string.sync_host_start)
        if (on) {
            val ip = HostRuntime.localIp(this) ?: "未知IP"
            val pin = HostRuntime.pin
            hostInfoText.text = "地址：http://$ip:${HostRuntime.port}\nPIN：$pin"
            val qrContent = "findit://sync?host=$ip&port=${HostRuntime.port}&pin=$pin"
            val bmp = QrUtils.generate(qrContent, 512)
            if (bmp != null) {
                qrImage.setImageBitmap(bmp)
                qrImage.visibility = View.VISIBLE
            }
        } else {
            hostInfoText.text = getString(R.string.sync_host_off)
            qrImage.setImageDrawable(null)
            qrImage.visibility = View.GONE
        }
    }

    private fun scanQr() = ensureCameraPermission {
        try {
            externalFlow++
            IntentIntegrator(this).initiateScan()
        } catch (e: Exception) {
            toast("无法启动扫码：${e.message}")
        }
    }

    private fun parseSyncQr(content: String): Boolean {
        return try {
            val uri = Uri.parse(content)
            if (uri.scheme != "findit") return false
            val host = uri.getQueryParameter("host") ?: return false
            val port = uri.getQueryParameter("port") ?: "$SYNC_PORT"
            val pin = uri.getQueryParameter("pin") ?: ""
            hostInput.setText("http://$host:$port")
            pinInput.setText(pin)
            connectHost()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun connectHost() {
        var url = hostInput.text.toString().trim()
        val pin = pinInput.text.toString().trim()
        if (url.isEmpty()) {
            toast("请输入主机地址")
            return
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://$url"
        if (pin.isEmpty()) {
            toast("请输入 PIN")
            return
        }
        SyncPrefs.setHost(this, url, pin, null)
        SyncPrefs.setLastSyncAt(this, 0L)
        doSyncWithFeedback("正在连接主机并同步…")
    }

    private fun doSyncWithFeedback(loadingMsg: String) {
        syncStatusText.text = loadingMsg
        SyncEngine.doSync(this, db) { outcome ->
            updateSyncStatus(outcome.message)
            if (outcome.ok) {
                refresh()
                toast(outcome.message)
            }
        }
    }

    private fun updateSyncStatus(msg: String) {
        syncStatusText.text = msg
    }

    // ---------- 结果回调 ----------

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // 从外部界面（相机/图库/语音/扫码/导入）返回：不再计为"离开前台"
        if (externalFlow > 0) externalFlow--

        // zxing 扫码结果
        val scanResult: IntentResult? = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (scanResult != null) {
            val content = scanResult.contents
            if (content != null && !parseSyncQr(content)) {
                toast("不是有效的同步二维码")
            }
            return
        }

        when (requestCode) {
            REQ_CAMERA -> handleCameraResult(resultCode, data)
            REQ_GALLERY -> handleGalleryResult(resultCode, data)
            REQ_SPEECH -> handleSpeechResult(resultCode, data)
            REQ_IMPORT -> if (resultCode == RESULT_OK && data?.data != null) onImportPicked(data.data!!)
        }
    }

    private fun handleSpeechResult(resultCode: Int, data: Intent?) {
        val target = voiceTarget
        voiceTarget = null
        if (resultCode != RESULT_OK || target == null) return
        val results = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        val text = results?.firstOrNull()
        if (text.isNullOrBlank()) {
            toast("没有听清，再试一次")
            return
        }
        target.setText(text)
        target.setSelection(text.length)
    }

    private fun handleCameraResult(resultCode: Int, data: Intent?) {
        val file = pendingPhotoFile
        if (resultCode == RESULT_OK) {
            val saved: String? = when {
                file != null && file.exists() && file.length() > 0 ->
                    copyToPhotos(file)?.also { file.delete() }
                else -> saveThumbBitmap(data)
            }
            if (saved != null) {
                // 编辑对话框内重拍：先暂存，点「保存」才落库，避免对话框保存覆盖丢照片
                if (editingId != null) onEditPhotoPicked(saved)
                else {
                    pendingPhotoPath = saved
                    showPreview(saved)
                }
            } else {
                toast("照片保存失败")
            }
        } else if (editingId == null) {
            toast("已取消拍照")
        }
        pendingPhotoFile = null
    }

    /** 编辑对话框：新照片就绪（拍照/图库返回），暂存并刷新对话框内预览 */
    private fun onEditPhotoPicked(saved: String) {
        editingNewPhoto = saved
        editingRemovePhoto = false
        val f = PhotoFiles.resolve(this, saved)
        val bmp = if (f != null) PhotoUtils.loadThumb(f.absolutePath, 128) else null
        editPhotoView?.let { v ->
            if (bmp != null) v.setImageBitmap(bmp) else v.setImageResource(R.drawable.ic_placeholder)
        }
        editDeleteBtn?.visibility = View.VISIBLE
    }

    private fun handleGalleryResult(resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            if (editingId == null) toast("已取消选择")
            return
        }
        val saved = importPhoto(uri)
        if (saved == null) {
            toast("照片保存失败")
            return
        }
        if (editingId != null) onEditPhotoPicked(saved)
        else {
            pendingPhotoPath = saved
            showPreview(saved)
        }
    }

    /** 把系统图库的 content Uri 拷入应用照片目录，返回文件名 */
    private fun importPhoto(uri: Uri): String? {
        return try {
            val dir = File(filesDir, "photos").apply { mkdirs() }
            val dest = File(dir, "photo_${System.currentTimeMillis()}.jpg")
            val copied = contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            } ?: return null
            if (copied <= 0) {
                dest.delete()
                return null
            }
            dest.name
        } catch (e: Exception) {
            null
        }
    }

    private fun copyToPhotos(src: File): String? {
        return try {
            val dir = File(filesDir, "photos").apply { mkdirs() }
            val dest = File(dir, "photo_${System.currentTimeMillis()}.jpg")
            src.copyTo(dest, overwrite = true)
            dest.name
        } catch (e: Exception) {
            null
        }
    }

    private fun saveThumbBitmap(data: Intent?): String? {
        val bmp = data?.extras?.get("data") as? Bitmap ?: return null
        return try {
            val dir = File(filesDir, "photos").apply { mkdirs() }
            val dest = File(dir, "photo_${System.currentTimeMillis()}.jpg")
            FileOutputStream(dest).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            dest.name
        } catch (e: Exception) {
            null
        } finally {
            bmp.recycle()
        }
    }

    private fun showPreview(path: String) {
        previewingThumb?.recycle()
        val file = PhotoFiles.resolve(this, path)
        previewingThumb = if (file != null) PhotoUtils.loadThumb(file.absolutePath, 128) else null
        previewingThumb?.let { photoPreview.setImageBitmap(it) }
        photoPreview.visibility = View.VISIBLE
        btnRemovePreview.visibility = View.VISIBLE
    }

    // ---------- 应用锁 ----------

    /** 需要时弹出锁屏：冷启动必锁；离开前台超过宽限时长也会锁 */
    private fun maybeLockScreen() {
        if (!AppLock.isEnabled(this) || unlocked) return
        if (lockOverlay != null) return
        val away = if (backgroundAt == 0L) Long.MAX_VALUE else SystemClock.elapsedRealtime() - backgroundAt
        // 正在外部界面（相机等）或只是短暂切走：视为已解锁，不打断
        if (externalFlow > 0 || away <= LOCK_GRACE_MS) {
            unlocked = true
            return
        }
        showLockScreen()
    }

    private fun showLockScreen() {
        if (lockOverlay != null) return
        dismissAllDialogs()
        hideKeyboard()
        val view = LayoutInflater.from(this).inflate(R.layout.lock_view, null)
        val pw = view.findViewById<EditText>(R.id.lockPassword)
        val error = view.findViewById<TextView>(R.id.lockError)
        val btnUnlock = view.findViewById<Button>(R.id.btnUnlock)
        val btnFingerprint = view.findViewById<Button>(R.id.btnFingerprint)
        val forget = view.findViewById<TextView>(R.id.lockForget)

        btnUnlock.setOnClickListener { attemptUnlock(pw, error) }
        pw.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptUnlock(pw, error)
                true
            } else false
        }
        if (AppLock.isBiometricEnabled(this) && biometricAvailable()) {
            btnFingerprint.visibility = View.VISIBLE
            btnFingerprint.setOnClickListener { showBiometricPrompt { unlockSuccessfully() } }
            // 弹锁屏后自动拉起指纹
            syncHandler.postDelayed({
                if (lockOverlay != null) showBiometricPrompt { unlockSuccessfully() }
            }, 350)
        }
        forget.setOnClickListener { showForgotPasswordDialog() }

        addContentView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        lockOverlay = view
        pw.requestFocus()
        syncHandler.postDelayed({
            if (lockOverlay != null) {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(pw, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 200)
    }

    private fun attemptUnlock(pw: EditText, error: TextView) {
        val now = SystemClock.elapsedRealtime()
        if (now < lockCooldownUntil) {
            val secs = ((lockCooldownUntil - now) / 1000 + 1).toInt()
            error.text = "尝试次数过多，请 $secs 秒后再试"
            error.visibility = View.VISIBLE
            return
        }
        if (AppLock.verify(this, pw.text.toString())) {
            wrongAttempts = 0
            error.visibility = View.GONE
            unlockSuccessfully()
        } else {
            wrongAttempts++
            pw.text.clear()
            if (wrongAttempts >= MAX_ATTEMPTS) {
                wrongAttempts = 0
                lockCooldownUntil = now + LOCK_COOLDOWN_MS
                error.text = "密码错误次数过多，请 30 秒后再试"
            } else {
                error.text = "密码错误，还可尝试 ${MAX_ATTEMPTS - wrongAttempts} 次"
            }
            error.visibility = View.VISIBLE
        }
    }

    private fun unlockSuccessfully() {
        lockOverlay?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
        lockOverlay = null
        unlocked = true
        backgroundAt = SystemClock.elapsedRealtime()
        hideKeyboard()
    }

    private fun showForgotPasswordDialog() {
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("忘记密码")
            .setMessage("密码无法找回。可以清除本机全部数据（记录、照片、同步设置）后重新设置密码。\n\n建议先在另一台设备上同步一份记录，或确认有备份。")
            .setPositiveButton("清除数据并重置") { _, _ -> wipeAndReset() }
            .setNegativeButton("取消", null)
        )
    }

    private fun wipeAndReset() {
        stopService(Intent(this, SyncHostService::class.java))
        try {
            db.close()
        } catch (e: Exception) {
            // ignore
        }
        deleteDatabase("findit.db")
        File(filesDir, "photos").deleteRecursively()
        getSharedPreferences("sync_prefs", Context.MODE_PRIVATE).edit().clear().apply()
        getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).edit().clear().apply()
        AppLock.disable(this)
        toast("已清除数据，正在重启…")
        finishAffinity()
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            )
        )
    }

    private fun showAppLockSettings() {
        if (!AppLock.isEnabled(this)) {
            promptSetPassword()
            return
        }
        val biometricLabel = if (AppLock.isBiometricEnabled(this)) "指纹解锁：已开启" else "指纹解锁：未开启"
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("应用锁")
                .setItems(arrayOf("修改密码", biometricLabel, "关闭应用锁")) { _, which ->
                    when (which) {
                        0 -> askPassword("修改密码") { promptSetPassword() }
                        1 -> toggleBiometric()
                        2 -> askPassword("关闭应用锁") {
                            AppLock.disable(this)
                            toast("应用锁已关闭")
                        }
                    }
                }
        )
    }

    /** 要求输入当前密码，验证通过后执行下一步 */
    private fun askPassword(title: String, onOk: () -> Unit) {
        val input = EditText(this).apply {
            hint = "请输入当前密码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextSize(15f)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("确定", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (AppLock.verify(this, input.text.toString())) {
                    dialog.dismiss()
                    onOk()
                } else {
                    input.error = "密码错误"
                }
            }
        }
        trackDialog(dialog)
        dialog.show()
    }

    private fun promptSetPassword() {
        val pw = EditText(this).apply {
            hint = "设置密码（至少 ${AppLock.MIN_LENGTH} 位）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextSize(15f)
        }
        val confirm = EditText(this).apply {
            hint = "再次输入密码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextSize(15f)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(pw)
            addView(confirm, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        val wasEnabled = AppLock.isEnabled(this)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (wasEnabled) "修改密码" else "开启应用锁")
            .setView(container)
            .setPositiveButton("确定", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val a = pw.text.toString()
                val b = confirm.text.toString()
                when {
                    a.length < AppLock.MIN_LENGTH -> pw.error = "密码至少 ${AppLock.MIN_LENGTH} 位"
                    a != b -> confirm.error = "两次输入不一致"
                    else -> {
                        AppLock.setPassword(this, a)
                        dialog.dismiss()
                        toast(if (wasEnabled) "密码已修改" else "应用锁已开启，下次进入需解锁")
                        if (!wasEnabled && !AppLock.isBiometricEnabled(this)) offerBiometric()
                    }
                }
            }
        }
        trackDialog(dialog)
        dialog.show()
    }

    private fun toggleBiometric() {
        if (!biometricAvailable()) {
            toast("本机不支持指纹，或尚未在系统中录入指纹")
            return
        }
        val on = !AppLock.isBiometricEnabled(this)
        AppLock.setBiometricEnabled(this, on)
        toast(if (on) "已开启指纹解锁" else "已关闭指纹解锁")
    }

    private fun offerBiometric() {
        if (!biometricAvailable()) return
        showTracked(
            AlertDialog.Builder(this)
                .setTitle("启用指纹解锁？")
                .setMessage("开启后用指纹即可快速解锁，也可随时在菜单「应用锁」里开关。")
                .setPositiveButton("启用") { _, _ ->
                    AppLock.setBiometricEnabled(this, true)
                    toast("已开启指纹解锁")
                }
                .setNegativeButton("暂不", null)
        )
    }

    private fun biometricAvailable(): Boolean =
        BiometricManager.from(this)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS

    private fun showBiometricPrompt(onSuccess: () -> Unit) {
        if (!biometricAvailable()) {
            toast("指纹不可用，请输入密码")
            return
        }
        try {
            val prompt = BiometricPrompt(
                this, ContextCompat.getMainExecutor(this),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        onSuccess()
                    }
                }
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle("解锁「放哪了」")
                .setSubtitle("使用指纹解锁")
                .setNegativeButtonText("改用密码")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .setConfirmationRequired(false)
                .build()
            prompt.authenticate(info)
        } catch (e: Exception) {
            toast("指纹解锁不可用，请输入密码")
        }
    }

    /** 记录弹窗，便于锁屏时收起（防止锁屏后仍有浮层可操作） */
    private fun trackDialog(dialog: Dialog) {
        trackedDialogs.add(dialog)
        dialog.setOnDismissListener { trackedDialogs.remove(dialog) }
    }

    private fun showTracked(builder: AlertDialog.Builder): AlertDialog {
        val dialog = builder.create()
        trackDialog(dialog)
        dialog.show()
        return dialog
    }

    private fun dismissAllDialogs() {
        for (d in ArrayList(trackedDialogs)) {
            try {
                d.dismiss()
            } catch (e: Exception) {
                // ignore
            }
        }
        trackedDialogs.clear()
    }

    // ---------- 工具 ----------

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun formatTime(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts))

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(nameInput.windowToken, 0)
    }
}
