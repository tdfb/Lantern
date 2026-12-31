// How the phone talks to the gateway. Plain Kotlin with nothing from Android,
// so that it can be tested against a real gateway.
plugins { id("org.jetbrains.kotlin.jvm") }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    api("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.google.zxing:core:3.5.4")
    // reads the Markdown that models write in
    val markdown = "0.33.0"
    implementation("org.commonmark:commonmark:$markdown")
    implementation("org.commonmark:commonmark-ext-gfm-tables:$markdown")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:$markdown")
    // Android has org.json built in; only the tests need a copy
    compileOnly("org.json:json:20261213")
    testImplementation("org.json:json:20261213")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // the built gateway, to test against
    System.getenv("LANTERN_GATEWAY")?.let { inputs.file(it) }
    testLogging { events("passed", "failed", "skipped") }
}
