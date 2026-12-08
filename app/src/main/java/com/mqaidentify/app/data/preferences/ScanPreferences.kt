package com.mqaidentify.app.data.preferences

import android.content.Context
import android.net.Uri

class ScanPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("mqa_guard_prefs", Context.MODE_PRIVATE)

    fun saveTreeUri(uri: Uri) {
        prefs.edit().putString(KEY_TREE_URI, uri.toString()).apply()
    }

    fun loadTreeUri(): Uri? {
        val raw = prefs.getString(KEY_TREE_URI, null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun saveVerifyTaggedWithDeepScan(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEEP_VERIFY_TAGGED, enabled).apply()
    }

    fun loadVerifyTaggedWithDeepScan(): Boolean {
        return prefs.getBoolean(KEY_DEEP_VERIFY_TAGGED, false)
    }

    companion object {
        private const val KEY_TREE_URI = "saved_tree_uri"
        private const val KEY_DEEP_VERIFY_TAGGED = "verify_tagged_deep_scan"
    }
}
