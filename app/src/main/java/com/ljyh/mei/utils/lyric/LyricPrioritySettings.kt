package com.ljyh.mei.utils.lyric

import android.content.Context
import androidx.datastore.preferences.core.edit
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.ljyh.mei.constants.LyricSourceVariantOverridesKey
import com.ljyh.mei.constants.LyricVariantOrderKey
import com.ljyh.mei.ui.model.LyricVariant
import com.ljyh.mei.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

data class LyricPrioritySettingsState(
    val globalOrder: List<LyricVariant> = LyricVariant.DefaultPriorityOrder,
    val sourceOverrides: Map<String, List<LyricVariant>> = emptyMap(),
) {
    fun orderFor(providerId: String?): List<LyricVariant> =
        providerId?.let(sourceOverrides::get) ?: globalOrder
}

internal fun normalizeLyricVariantOrder(
    values: List<LyricVariant>,
    defaultOrder: List<LyricVariant> = LyricVariant.DefaultPriorityOrder,
): List<LyricVariant> {
    val default = defaultOrder.distinct()
    val result = values.filter { it in default }.distinct().toMutableList()
    for (variant in default) {
        if (variant in result) continue
        val defaultIndex = default.indexOf(variant)
        val next = default.drop(defaultIndex + 1).firstOrNull { it in result }
        if (next == null) result.add(variant) else result.add(result.indexOf(next), variant)
    }
    return result
}

internal fun decodeLyricVariantOrder(value: String?): List<LyricVariant> {
    val values = value?.split(',')?.mapNotNull { name ->
        LyricVariant.entries.firstOrNull { it.name == name.trim() }
    }.orEmpty()
    return normalizeLyricVariantOrder(values)
}

internal fun encodeLyricVariantOrder(order: List<LyricVariant>): String =
    normalizeLyricVariantOrder(order).joinToString(",") { it.name }

private val lyricPriorityGson = Gson()
private val lyricVariantOverrideType = object : TypeToken<Map<String, List<String>>>() {}.type

internal fun decodeLyricVariantOverrides(value: String?): Map<String, List<LyricVariant>> {
    if (value.isNullOrBlank()) return emptyMap()
    val decoded = runCatching {
        lyricPriorityGson.fromJson<Map<String, List<String>>>(value, lyricVariantOverrideType)
    }.getOrNull() ?: return emptyMap()
    return buildMap {
        decoded.forEach { (providerId, names) ->
            val id = providerId.trim()
            if (id.isEmpty() || names == null) return@forEach
            val values = names.mapNotNull { name ->
                LyricVariant.entries.firstOrNull { it.name == name }
            }
            put(id, normalizeLyricVariantOrder(values))
        }
    }
}

internal fun encodeLyricVariantOverrides(overrides: Map<String, List<LyricVariant>>): String =
    lyricPriorityGson.toJson(overrides.mapValues { (_, order) ->
        normalizeLyricVariantOrder(order).map(LyricVariant::name)
    })

@Singleton
class LyricPrioritySettingsStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settings: StateFlow<LyricPrioritySettingsState> = context.dataStore.data
        .map { preferences ->
            LyricPrioritySettingsState(
                globalOrder = decodeLyricVariantOrder(preferences[LyricVariantOrderKey]),
                sourceOverrides = decodeLyricVariantOverrides(preferences[LyricSourceVariantOverridesKey]),
            )
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, LyricPrioritySettingsState())

    suspend fun setGlobalOrder(order: List<LyricVariant>) {
        val encoded = encodeLyricVariantOrder(order)
        context.dataStore.edit { it[LyricVariantOrderKey] = encoded }
    }

    suspend fun resetGlobalOrder() {
        context.dataStore.edit { it.remove(LyricVariantOrderKey) }
    }

    suspend fun addSourceRule(providerId: String) {
        if (providerId.isBlank()) return
        context.dataStore.edit { preferences ->
            val overrides = decodeLyricVariantOverrides(preferences[LyricSourceVariantOverridesKey])
            if (providerId in overrides) return@edit
            val global = decodeLyricVariantOrder(preferences[LyricVariantOrderKey])
            preferences[LyricSourceVariantOverridesKey] =
                encodeLyricVariantOverrides(overrides + (providerId to global))
        }
    }

    suspend fun setSourceOrder(providerId: String, order: List<LyricVariant>) {
        context.dataStore.edit { preferences ->
            val overrides = decodeLyricVariantOverrides(preferences[LyricSourceVariantOverridesKey])
            if (providerId !in overrides) return@edit
            preferences[LyricSourceVariantOverridesKey] =
                encodeLyricVariantOverrides(overrides + (providerId to order))
        }
    }

    suspend fun removeSourceRule(providerId: String) {
        context.dataStore.edit { preferences ->
            val overrides = decodeLyricVariantOverrides(preferences[LyricSourceVariantOverridesKey])
            if (providerId !in overrides) return@edit
            val updated = overrides - providerId
            if (updated.isEmpty()) preferences.remove(LyricSourceVariantOverridesKey)
            else preferences[LyricSourceVariantOverridesKey] = encodeLyricVariantOverrides(updated)
        }
    }
}
