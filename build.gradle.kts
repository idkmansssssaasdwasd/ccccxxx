plugins {
    java
}

group = "dev.customdisc"
version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.3-R0.1-SNAPSHOT")
    // Provided at runtime by the plugin.yml "libraries:" section (Paper downloads it from Maven Central)
    compileOnly("org.tukaani:xz:1.10")
    compileOnly("com.google.code.gson:gson:2.11.0")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("plugin.yml") { expand(props) }
    // The resource pack source is embedded in the jar; the plugin builds the final (dynamic) pack at runtime.
    from("resourcepack") { into("resourcepack") }
}

tasks.jar {
    archiveBaseName.set("CustomDisc")
    archiveClassifier.set("")
}
