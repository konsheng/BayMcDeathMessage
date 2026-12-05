plugins {
    id("java")
    id("com.gradleup.shadow") version "9.6.1"
}

group = "com.baymc"
version = "1.0.0"

tasks.register("printVersion") {
    val pluginVersion = project.version.toString()
    doLast { println(pluginVersion) }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

val serverApi = if (providers.gradleProperty("useFoliaApi").isPresent) {
    "dev.folia:folia-api:26.1.2.build.8-stable"
} else {
    "io.papermc.paper:paper-api:26.1.2.build.74-stable"
}

dependencies {
    compileOnly(serverApi)
    implementation("org.bstats:bstats-bukkit:3.2.1")
    testImplementation(serverApi)
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java.toolchain.languageVersion = JavaLanguageVersion.of(25)

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
}

tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") { expand("version" to pluginVersion) }
}

tasks.jar {
    enabled = false
    dependsOn(tasks.shadowJar)
}

tasks.shadowJar {
    archiveClassifier.set("")
    relocate("org.bstats", "com.baymc.deathmessage.lib.bstats")
    from("LICENSE") { into("META-INF") }
}

tasks.test {
    useJUnitPlatform()
}
