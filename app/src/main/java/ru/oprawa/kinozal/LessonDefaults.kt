package ru.oprawa.kinozal

import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener

/** No Context, backing file or map. Even optional player preferences expire on exit. */
internal object LessonDefaults : SharedPreferences, SharedPreferences.Editor {
    override fun getAll() = emptyMap<String, Any>()
    override fun contains(key: String?) = false
    override fun getString(key: String?, defValue: String?) = defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String?, defValue: Int) = defValue
    override fun getLong(key: String?, defValue: Long) = defValue
    override fun getFloat(key: String?, defValue: Float) = defValue
    override fun getBoolean(key: String?, defValue: Boolean) = defValue
    override fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener?) {}
    override fun edit() = this
    override fun putString(key: String?, value: String?) = this
    override fun putStringSet(key: String?, values: MutableSet<String>?) = this
    override fun putInt(key: String?, value: Int) = this
    override fun putLong(key: String?, value: Long) = this
    override fun putFloat(key: String?, value: Float) = this
    override fun putBoolean(key: String?, value: Boolean) = this
    override fun remove(key: String?) = this
    override fun clear() = this
    override fun apply() {}
    override fun commit() = false
}
