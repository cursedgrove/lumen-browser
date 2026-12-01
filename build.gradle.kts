plugins {
    id("com.android.application") version "9.1.1" apply false
    // AGP 9 compiles Kotlin itself; declaring KGP here only upgrades the compiler it uses
    // (GeckoView 161 ships a Kotlin 2.4 standard library).
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
}
