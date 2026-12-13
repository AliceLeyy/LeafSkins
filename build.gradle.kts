plugins { java }

version = "1.0.0"
group = "dev.leafskins"
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
repositories { mavenCentral() }

val leaf by configurations.creating
configurations.compileOnly { extendsFrom(leaf) }
configurations.testImplementation { extendsFrom(leaf) }

dependencies {
    leaf(files(".deps/leaf-api.jar", ".deps/brigadier.jar"))
    leaf("net.kyori:adventure-text-minimessage:5.2.0")
    leaf("net.kyori:adventure-text-serializer-plain:5.2.0")
    leaf("com.google.code.gson:gson:2.14.0")
    leaf("org.yaml:snakeyaml:2.6")
    leaf("com.github.ben-manes.caffeine:caffeine:3.2.4")
    leaf("org.xerial:sqlite-jdbc:3.49.1.0")
    leaf("org.slf4j:slf4j-api:2.0.18")
    leaf("com.google.guava:guava:33.6.0-jre")
    implementation("com.zaxxer:HikariCP:7.0.2")
    implementation("org.mariadb.jdbc:mariadb-java-client:3.5.6") { isTransitive = false }
    implementation("org.apache.httpcomponents.client5:httpclient5:5.5.1")
    testImplementation("org.mockito:mockito-core:5.23.0")
    testRuntimeOnly("net.kyori:adventure-text-logger-slf4j:5.2.0")
    testRuntimeOnly("org.apache.logging.log4j:log4j-api:2.26.0")
    testRuntimeOnly("org.joml:joml:1.10.9")
    testRuntimeOnly("net.md-5:bungeecord-chat:1.21-R0.2") { isTransitive = false }
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
configurations.runtimeClasspath { exclude(group = "org.slf4j") }

tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
tasks.test { useJUnitPlatform(); maxHeapSize = "192m" }
tasks.jar {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from({ configurations.runtimeClasspath.get().map { zipTree(it) } })
    exclude("module-info.class", "**/module-info.class", "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
    manifest.attributes["Multi-Release"] = "true"
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
tasks.register("prepareOffline") {
    doLast {
        listOf(configurations.compileClasspath, configurations.testCompileClasspath, configurations.testRuntimeClasspath, configurations.runtimeClasspath).forEach {
            it.get().files.forEach { file -> check(file.exists()) { "Run scripts/prepare.sh first" } }
        }
    }
}
