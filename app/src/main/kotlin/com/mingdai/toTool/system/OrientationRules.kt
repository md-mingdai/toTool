package com.mingdai.toTool.system

import android.content.Context
import org.json.JSONObject

/** 包名 → OrientationOption.value 的持久化规则；没有规则的包使用全局方向。 */
object OrientationRules {
    private const val PREFS = "orientation_rules"
    private const val KEY_RULES = "rules"

    fun load(context: Context): Map<String, Int> {
        val text = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RULES, null) ?: return emptyMap()
        return runCatching {
            val json = JSONObject(text)
            buildMap {
                json.keys().forEach { packageName ->
                    val value = json.optInt(packageName, Int.MIN_VALUE)
                    if (value != Int.MIN_VALUE) put(packageName, value)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun save(context: Context, rules: Map<String, Int>) {
        val json = JSONObject()
        rules.forEach { (packageName, value) -> json.put(packageName, value) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RULES, json.toString())
            .apply()
    }

    fun optionValue(rules: Map<String, Int>, packageName: String?): Int? =
        packageName?.let(rules::get)
}
