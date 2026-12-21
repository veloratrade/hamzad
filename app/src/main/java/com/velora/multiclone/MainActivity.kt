package com.velora.multiclone

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.velora.multiclone.core.Clone

class MainActivity : AppCompatActivity() {
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var loading: View
    private val adapter = CloneAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        loading = findViewById(R.id.loading)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<ExtendedFloatingActionButton>(R.id.add).setOnClickListener {
            startActivity(Intent(this, PickAppActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        loading.visibility = View.VISIBLE
        Engine.run({ Engine.listClones(this) }) { result ->
            loading.visibility = View.GONE
            val clones = result.getOrElse {
                Toast.makeText(this, getString(R.string.engine_error, it.message ?: ""), Toast.LENGTH_LONG).show()
                emptyList()
            }
            adapter.submit(clones)
            empty.visibility = if (clones.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun launch(clone: Clone) {
        Toast.makeText(this, getString(R.string.launching, clone.displayName), Toast.LENGTH_SHORT).show()
        Engine.run({ Engine.launch(clone) }) { result ->
            if (result.getOrDefault(false) != true) {
                Toast.makeText(this, R.string.launch_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun addShortcut(clone: Clone) {
        if (!Shortcuts.supported(this)) {
            Toast.makeText(this, R.string.shortcut_unsupported, Toast.LENGTH_LONG).show(); return
        }
        val ok = Shortcuts.request(this, clone)
        Toast.makeText(
            this, if (ok) R.string.shortcut_requested else R.string.shortcut_failed, Toast.LENGTH_LONG
        ).show()
    }

    private fun confirmDelete(clone: Clone) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_title, clone.displayName))
            .setMessage(R.string.delete_message)
            .setPositiveButton(R.string.delete) { _, _ -> delete(clone) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun delete(clone: Clone) {
        loading.visibility = View.VISIBLE
        Engine.run({ Engine.delete(clone) }) { result ->
            if (result.isSuccess) {
                Shortcuts.remove(this, clone)
                Toast.makeText(this, getString(R.string.deleted, clone.displayName), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.delete_failed, result.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
            }
            refresh()
        }
    }

    private inner class CloneAdapter : RecyclerView.Adapter<CloneAdapter.Holder>() {
        private var items: List<Clone> = emptyList()

        fun submit(newItems: List<Clone>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val title: TextView = v.findViewById(R.id.title)
            val subtitle: TextView = v.findViewById(R.id.subtitle)
            val launch: MaterialButton = v.findViewById(R.id.launch)
            val shortcut: MaterialButton = v.findViewById(R.id.shortcut)
            val delete: MaterialButton = v.findViewById(R.id.delete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_clone, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val clone = items[position]
            h.title.text = clone.displayName
            h.subtitle.text = clone.packageName
            h.icon.setImageDrawable(
                runCatching { packageManager.getApplicationIcon(clone.packageName) }
                    .getOrElse { getDrawable(R.mipmap.ic_launcher) }
            )
            h.itemView.setOnClickListener { launch(clone) }
            h.launch.setOnClickListener { launch(clone) }
            h.shortcut.setOnClickListener { addShortcut(clone) }
            h.delete.setOnClickListener { confirmDelete(clone) }
        }
    }
}
