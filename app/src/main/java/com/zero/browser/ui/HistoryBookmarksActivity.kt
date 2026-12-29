package com.zero.browser.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zero.browser.databinding.ActivityListBinding
import com.zero.browser.databinding.ItemSimpleEntryBinding
import com.zero.browser.prefs.BrowserPrefs

class HistoryBookmarksActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListBinding
    private lateinit var prefs: BrowserPrefs
    private var isBookmarksMode = false
    private val entries = mutableListOf<Pair<String, String>>()
    private lateinit var adapter: EntryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.setup(this, binding.listRoot, binding.toolbarWrapper)

        prefs = BrowserPrefs(this)
        isBookmarksMode = intent.getBooleanExtra(EXTRA_BOOKMARKS, false)
        binding.tvListTitle.text = if (isBookmarksMode) "Bookmarks" else "History"

        adapter = EntryAdapter()
        binding.rvEntries.layoutManager = LinearLayoutManager(this)
        binding.rvEntries.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }
        binding.btnClearList.setOnClickListener {
            val label = if (isBookmarksMode) "bookmarks" else "history"
            MaterialAlertDialogBuilder(this)
                .setTitle("Clear all $label?")
                .setPositiveButton("Clear") { _, _ ->
                    if (isBookmarksMode) prefs.clearBookmarks() else prefs.clearHistory()
                    reload()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        reload()
    }

    private fun reload() {
        entries.clear()
        if (isBookmarksMode) {
            prefs.getBookmarks().forEach { entries.add(it.title to it.url) }
        } else {
            prefs.getHistory().forEach { entries.add(it.title to it.url) }
        }
        adapter.notifyDataSetChanged()
        binding.tvEmptyList.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    inner class EntryAdapter : RecyclerView.Adapter<EntryAdapter.VH>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemSimpleEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val (title, url) = entries[position]
            holder.b.tvEntryTitle.text = title
            holder.b.tvEntryUrl.text = url
            holder.b.root.setOnClickListener {
                setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_URL, url))
                finish()
            }
            holder.b.btnDeleteEntry.setOnClickListener {
                if (isBookmarksMode) prefs.removeBookmark(url) else prefs.removeHistory(url)
                reload()
            }
        }

        override fun getItemCount(): Int = entries.size

        inner class VH(val b: ItemSimpleEntryBinding) : RecyclerView.ViewHolder(b.root)
    }

    companion object {
        const val EXTRA_BOOKMARKS = "extra_bookmarks"
        const val RESULT_URL = "result_url"
    }
}
