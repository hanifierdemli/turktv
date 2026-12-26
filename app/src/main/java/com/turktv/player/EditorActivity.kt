package com.turktv.player

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Telefonda kanal, film ve dizi ekleme, silme, sıralama. Kaydet'e basınca Gist'e yazılır. */
class EditorActivity : Activity() {

    private lateinit var lib: Library
    private var sec = 0
    private var dirty = false
    private lateinit var prefs: SharedPreferences
    private lateinit var listView: ListView
    private lateinit var status: TextView
    private val secTabs = ArrayList<TextView>()
    private val adapter = ItemAdapter()

    private val accent = Color.parseColor("#E11D48")
    private val gray = Color.parseColor("#9CA3AF")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun builder(): AlertDialog.Builder =
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("turktv", MODE_PRIVATE)
        lib = try {
            Library.fromJson(LibraryStore.current.toJson())
        } catch (e: Exception) {
            Library()
        }
        buildUi()
        refresh()
    }

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#111827"))
        setContentView(root)

        val title = TextView(this)
        title.text = "Düzenle"
        title.setTextColor(Color.WHITE)
        title.textSize = 20f
        title.setPadding(dp(16), dp(14), dp(16), dp(6))
        root.addView(title)

        val tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        val names = arrayOf("Kanallar", "Filmler", "Diziler")
        for (i in 0..2) {
            val tv = TextView(this)
            tv.text = names[i]
            tv.textSize = 15f
            tv.gravity = Gravity.CENTER
            tv.setPadding(dp(8), dp(10), dp(8), dp(10))
            tv.setOnClickListener {
                sec = i
                refresh()
            }
            secTabs.add(tv)
            tabs.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabs)

        listView = ListView(this)
        listView.adapter = adapter
        listView.divider = null
        listView.setOnItemClickListener { _, _, position, _ -> showItemDialog(position) }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            showItemMenu(position)
            true
        }
        root.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        status = TextView(this)
        status.setTextColor(gray)
        status.textSize = 12f
        status.setPadding(dp(16), dp(4), dp(16), dp(4))
        status.text = "Dokun: düzenle · Uzun bas: taşı veya sil"
        root.addView(status)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.addView(barButton("+ Ekle") { showItemDialog(-1) }, barParams())
        bar.addView(barButton("Sekmeler") { showTabsDialog() }, barParams())
        bar.addView(barButton("Ayarlar") { showSettingsDialog() }, barParams())
        bar.addView(barButton("Kaydet") { save() }, barParams())
        root.addView(bar)
    }

    private fun barParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun barButton(label: String, action: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 12f
        b.setOnClickListener { action() }
        return b
    }

    private fun refresh() {
        for (i in secTabs.indices) {
            val sel = i == sec
            secTabs[i].setTextColor(if (sel) Color.WHITE else gray)
            secTabs[i].setBackgroundColor(if (sel) accent else Color.TRANSPARENT)
        }
        adapter.notifyDataSetChanged()
    }

    private fun markDirty() {
        dirty = true
        refresh()
    }

    private inner class ItemAdapter : BaseAdapter() {
        override fun getCount(): Int = lib.sections[sec].size
        override fun getItem(position: Int): Any = lib.sections[sec][position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(this@EditorActivity).apply {
                setTextColor(Color.WHITE)
                textSize = 16f
                setPadding(dp(16), dp(10), dp(16), dp(10))
            }
            val item = lib.sections[sec][position]
            val sb = StringBuilder()
            if (item.categories.isNotEmpty()) sb.append(item.categories.joinToString(", "))
            if (sb.isNotEmpty()) sb.append("  ·  ")
            if (item.kind == 2) {
                var n = 0
                for (s in item.seasons) n += s.episodes.size
                sb.append(n).append(" bölüm")
            } else {
                sb.append(item.sources.size).append(" kaynak")
            }
            tv.text = item.title + "\n" + sb.toString()
            return tv
        }
    }

    // ---------------------------------------------------------------- kayıt düzenleme

    private fun addField(col: LinearLayout, label: String, value: String, lines: Int): EditText {
        val tv = TextView(this)
        tv.text = label
        tv.alpha = 0.7f
        tv.textSize = 13f
        tv.setPadding(0, dp(12), 0, 0)
        col.addView(tv)
        val et = EditText(this)
        et.setText(value)
        if (lines > 1) {
            et.minLines = lines
            et.gravity = Gravity.TOP or Gravity.START
            et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else {
            et.setSingleLine(true)
            et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        col.addView(et)
        return et
    }

    private fun showItemDialog(index: Int) {
        val existing = if (index >= 0) lib.sections[sec][index] else null
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(8), dp(20), dp(8))

        val nameEt = addField(col, "Ad", existing?.title ?: "", 1)
        val catEt = addField(
            col,
            "Kategoriler (virgülle)",
            existing?.categories?.joinToString(", ") ?: "",
            1
        )
        val srcEt = if (sec == 2) {
            addField(
                col,
                "Sezonlar ve bölümler\n# 1. Sezon\n1. Bölüm | adres1 | adres2",
                Library.seasonsToText(existing?.seasons ?: mutableListOf()),
                8
            )
        } else {
            addField(
                col,
                "Kaynaklar (her satıra bir adres)",
                existing?.sources?.joinToString("\n") ?: "",
                4
            )
        }

        val scroll = ScrollView(this)
        scroll.addView(col)
        val b = builder()
            .setTitle(if (existing == null) "Yeni" else "Düzenle")
            .setView(scroll)
            .setPositiveButton("Kaydet", null)
            .setNegativeButton("İptal", null)
        if (existing != null) {
            b.setNeutralButton("Sil") { _, _ -> confirmDelete(index) }
        }
        val dlg = b.create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = nameEt.text.toString().trim()
            if (title.isEmpty()) {
                toast("Ad boş olamaz")
                return@setOnClickListener
            }
            val clash = lib.sections[sec].any { it.title == title && it !== existing }
            if (clash) {
                toast("Bu ad zaten var")
                return@setOnClickListener
            }
            val cats = catEt.text.toString().split(",")
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().toMutableList()

            var seasons: MutableList<Season> = mutableListOf()
            var sources: MutableList<String> = mutableListOf()
            if (sec == 2) {
                seasons = Library.textToSeasons(srcEt.text.toString())
                if (seasons.isEmpty()) {
                    toast("En az bir bölüm ve adres gerekli")
                    return@setOnClickListener
                }
            } else {
                sources = srcEt.text.toString().lines()
                    .map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                if (sources.isEmpty()) {
                    toast("En az bir kaynak adresi gerekli")
                    return@setOnClickListener
                }
            }

            val target = existing ?: Item(sec, title).also { lib.sections[sec].add(it) }
            target.title = title
            target.categories = cats
            if (sec == 2) target.seasons = seasons else target.sources = sources
            markDirty()
            dlg.dismiss()
        }
    }

    private fun confirmDelete(index: Int) {
        val item = lib.sections[sec].getOrNull(index) ?: return
        builder()
            .setMessage("\"" + item.title + "\" silinsin mi?")
            .setPositiveButton("Sil") { _, _ ->
                lib.sections[sec].removeAt(index)
                markDirty()
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun showItemMenu(index: Int) {
        val labels = arrayOf("Yukarı taşı", "Aşağı taşı", "Sil")
        builder().setItems(labels) { _, which ->
            val list = lib.sections[sec]
            when (which) {
                0 -> if (index > 0) {
                    val t = list[index]
                    list[index] = list[index - 1]
                    list[index - 1] = t
                    markDirty()
                }
                1 -> if (index < list.size - 1) {
                    val t = list[index]
                    list[index] = list[index + 1]
                    list[index + 1] = t
                    markDirty()
                }
                else -> confirmDelete(index)
            }
        }.show()
    }

    // ---------------------------------------------------------------- sekmeler

    private fun showTabsDialog() {
        val cats = lib.categories(sec)
        if (cats.isEmpty()) {
            toast("Henüz kategori yok")
            return
        }
        builder()
            .setTitle("Sekme sırası")
            .setItems(cats.toTypedArray()) { _, which -> showTabMove(cats, which) }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun showTabMove(cats: List<String>, which: Int) {
        val labels = arrayOf("Sola taşı", "Sağa taşı")
        builder().setTitle(cats[which]).setItems(labels) { _, w ->
            val list = cats.toMutableList()
            val j = which + (if (w == 0) -1 else 1)
            if (j in list.indices) {
                val t = list[which]
                list[which] = list[j]
                list[j] = t
                lib.tabOrder[sec].clear()
                lib.tabOrder[sec].addAll(list)
                markDirty()
            }
            showTabsDialog()
        }.show()
    }

    // ---------------------------------------------------------------- ayarlar ve kaydetme

    private fun showSettingsDialog() {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(8), dp(20), dp(8))
        val idEt = addField(col, "Gist kimliği", prefs.getString("gist_id", "") ?: "", 1)
        val tokenEt = addField(
            col,
            "GitHub anahtarı (gist izinli)",
            prefs.getString("gist_token", "") ?: "",
            1
        )
        tokenEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val fileEt = addField(
            col,
            "Dosya adı",
            prefs.getString("gist_file", "list.json") ?: "list.json",
            1
        )
        val scroll = ScrollView(this)
        scroll.addView(col)
        builder()
            .setTitle("Ayarlar")
            .setView(scroll)
            .setPositiveButton("Kaydet") { _, _ ->
                var file = fileEt.text.toString().trim()
                if (file.isEmpty()) file = "list.json"
                prefs.edit()
                    .putString("gist_id", idEt.text.toString().trim())
                    .putString("gist_token", tokenEt.text.toString().trim())
                    .putString("gist_file", file)
                    .apply()
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun save() {
        val gistId = (prefs.getString("gist_id", "") ?: "").trim()
        val token = (prefs.getString("gist_token", "") ?: "").trim()
        val file = (prefs.getString("gist_file", "list.json") ?: "list.json").trim()
        if (gistId.isEmpty() || token.isEmpty()) {
            toast("Önce Ayarlar'a Gist kimliği ve anahtarı girin")
            showSettingsDialog()
            return
        }
        val json = lib.toJson()
        val parsed = try {
            Library.fromJson(json)
        } catch (e: Exception) {
            null
        }
        if (parsed == null || parsed.isEmpty()) {
            toast("Liste boş ya da bozuk")
            return
        }
        status.text = "Kaydediliyor…"
        Thread {
            var error: String? = null
            try {
                Net.patchGist(gistId, token, file, json)
            } catch (e: Exception) {
                error = e.message ?: "Hata"
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (error == null) {
                    LibraryStore.replace(applicationContext, parsed, json)
                    LibraryStore.localEditAt = System.currentTimeMillis()
                    dirty = false
                    status.text = "Kaydedildi ✓"
                    toast("Kaydedildi")
                } else {
                    status.text = "Kaydedilemedi: $error"
                    toast("Kaydedilemedi\n$error")
                }
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!dirty) {
            finish()
            return
        }
        builder()
            .setMessage("Kaydedilmemiş değişiklikler var. Yine de çıkılsın mı?")
            .setPositiveButton("Çık") { _, _ -> finish() }
            .setNegativeButton("Kal", null)
            .show()
    }
}
