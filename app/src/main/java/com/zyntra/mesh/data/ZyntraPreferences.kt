package com.zyntra.mesh.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.zyntraDataStore by preferencesDataStore(name = "zyntra_preferences")

enum class PowerMode(val label: String, val description: String, val scanWindowMs: Long, val scanIntervalMs: Long, val beaconIntervalMs: Long) {
    PERFORMANCE("High Power", "Continuous low-latency scanning and fast 8s beacons", 6_000L, 1_500L, 8_000L),
    BALANCED("Balanced", "Adaptive duty cycle scanning and 12s heartbeat beacons", 4_000L, 4_000L, 12_000L),
    SURVIVAL("Survival 60s", "Ultra-low battery mode with 60s beacon and brief scan bursts", 2_000L, 18_000L, 60_000L)
}

data class MedicalCard(
    val fullName: String = "",
    val bloodType: String = "Unknown",
    val allergies: String = "",
    val medications: String = "",
    val emergencyNotes: String = "",
    val includeInSos: Boolean = true
) {
    fun toCompactSummary(): String {
        val parts = buildList {
            if (bloodType.isNotBlank() && bloodType != "Unknown") add("Blood:$bloodType")
            if (allergies.isNotBlank()) add("Allergies:${allergies.take(40)}")
            if (medications.isNotBlank()) add("Meds:${medications.take(40)}")
            if (emergencyNotes.isNotBlank()) add("Notes:${emergencyNotes.take(50)}")
        }
        return parts.joinToString(" | ")
    }
}

data class UserSettings(
    val callsign: String = "Operator",
    val isDarkTheme: Boolean = true,
    val isRescueMode: Boolean = false,
    val isStealthMode: Boolean = false,
    val sosStealthFavoritesOnly: Boolean = false,
    val powerMode: PowerMode = PowerMode.BALANCED,
    val medicalCard: MedicalCard = MedicalCard()
)

class ZyntraPreferences(private val context: Context) {

    private object Keys {
        val CALLSIGN = stringPreferencesKey("callsign")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val RESCUE_MODE = booleanPreferencesKey("rescue_mode")
        val STEALTH_MODE = booleanPreferencesKey("stealth_mode")
        val SOS_STEALTH_FAVORITES = booleanPreferencesKey("sos_stealth_favorites")
        val POWER_MODE = stringPreferencesKey("power_mode")
        val MED_NAME = stringPreferencesKey("med_name")
        val MED_BLOOD = stringPreferencesKey("med_blood")
        val MED_ALLERGIES = stringPreferencesKey("med_allergies")
        val MED_MEDS = stringPreferencesKey("med_meds")
        val MED_NOTES = stringPreferencesKey("med_notes")
        val MED_INCLUDE_SOS = booleanPreferencesKey("med_include_sos")
    }

    val settingsFlow: Flow<UserSettings> = context.zyntraDataStore.data.map { prefs ->
        val power = runCatching {
            PowerMode.valueOf(prefs[Keys.POWER_MODE] ?: PowerMode.BALANCED.name)
        }.getOrDefault(PowerMode.BALANCED)

        UserSettings(
            callsign = prefs[Keys.CALLSIGN]?.ifBlank { "Operator" } ?: "Operator",
            isDarkTheme = prefs[Keys.DARK_THEME] ?: true,
            isRescueMode = prefs[Keys.RESCUE_MODE] ?: false,
            isStealthMode = prefs[Keys.STEALTH_MODE] ?: false,
            sosStealthFavoritesOnly = prefs[Keys.SOS_STEALTH_FAVORITES] ?: false,
            powerMode = power,
            medicalCard = MedicalCard(
                fullName = prefs[Keys.MED_NAME] ?: "",
                bloodType = prefs[Keys.MED_BLOOD] ?: "Unknown",
                allergies = prefs[Keys.MED_ALLERGIES] ?: "",
                medications = prefs[Keys.MED_MEDS] ?: "",
                emergencyNotes = prefs[Keys.MED_NOTES] ?: "",
                includeInSos = prefs[Keys.MED_INCLUDE_SOS] ?: true
            )
        )
    }

    suspend fun setCallsign(value: String) {
        context.zyntraDataStore.edit { it[Keys.CALLSIGN] = value.trim().take(24).ifBlank { "Operator" } }
    }

    suspend fun setDarkTheme(dark: Boolean) {
        context.zyntraDataStore.edit { it[Keys.DARK_THEME] = dark }
    }

    suspend fun setRescueMode(rescue: Boolean) {
        context.zyntraDataStore.edit { it[Keys.RESCUE_MODE] = rescue }
    }

    suspend fun setStealthMode(stealth: Boolean) {
        context.zyntraDataStore.edit { it[Keys.STEALTH_MODE] = stealth }
    }

    suspend fun setSosStealthFavoritesOnly(stealthOnly: Boolean) {
        context.zyntraDataStore.edit { it[Keys.SOS_STEALTH_FAVORITES] = stealthOnly }
    }

    suspend fun setPowerMode(mode: PowerMode) {
        context.zyntraDataStore.edit { it[Keys.POWER_MODE] = mode.name }
    }

    suspend fun saveMedicalCard(card: MedicalCard) {
        context.zyntraDataStore.edit {
            it[Keys.MED_NAME] = card.fullName.trim().take(48)
            it[Keys.MED_BLOOD] = card.bloodType.trim().take(16)
            it[Keys.MED_ALLERGIES] = card.allergies.trim().take(120)
            it[Keys.MED_MEDS] = card.medications.trim().take(120)
            it[Keys.MED_NOTES] = card.emergencyNotes.trim().take(180)
            it[Keys.MED_INCLUDE_SOS] = card.includeInSos
        }
    }

    suspend fun clearAllPreferences() {
        context.zyntraDataStore.edit { it.clear() }
    }
}
