// AGP 9 ima ugrađenu podršku za Kotlin, pa se plugin org.jetbrains.kotlin.android ne primjenjuje.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
