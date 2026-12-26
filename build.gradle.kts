plugins {
    alias(libs.plugins.android.application) apply false
    // Nur für die Kotlin-Version im Klassenpfad: AGP 9 bringt die Kotlin-Unterstützung selbst mit,
    // das Plugin wird im Modul daher nicht angewendet.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
