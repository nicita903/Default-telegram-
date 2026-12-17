plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(21) }
dependencies {
    implementation("org.signal:libsignal-client:0.109.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.googlecode.libphonenumber:libphonenumber:9.0.20")
    implementation("com.google.protobuf:protobuf-javalite:4.33.5")
    compileOnly("org.json:json:20250517")
    testImplementation("org.json:json:20250517")
    testImplementation("com.google.zxing:core:3.5.3")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    implementation(project(":defaultcore"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("junit:junit:4.13.2")
}
tasks.test {
    val live = providers.environmentVariable("DEFAULT_SIGNAL_LIVE_TEST").orNull == "1"
    inputs.property("liveSignal", live)
    outputs.upToDateWhen { !live }
}
