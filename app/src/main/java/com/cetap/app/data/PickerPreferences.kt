package com.cetap.app.data

import android.content.Context

class PickerPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun isRankAllPlayersEnabled(): Boolean =
        prefs.getBoolean(KEY_RANK_ALL_PLAYERS, false)

    fun setRankAllPlayersEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RANK_ALL_PLAYERS, enabled).apply()
    }

    companion object {
        private const val PREFS_NAME = "cetap_picker_prefs"
        private const val KEY_RANK_ALL_PLAYERS = "rank_all_players"
    }
}
