plugins {
    java
}

group = "me.customdisc"
version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://maven.maxhenkel.de/repository/public")
}

dependencies {
    // Paper 26.3 API (Minecraft 26.3). The "+" picks the newest 26.3 build, including -beta builds.
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")

    // Simple Voice Chat API: streams audio to players without any per-track resource pack.
    compileOnly("de.maxhenkel.voicechat:voicechat-api:2.5.0")

    // Used only to unpack the auto-downloaded ffmpeg archive. Paper downloads these at
    // server start through the `libraries:` list in plugin.yml, so they are NOT bundled.
    compileOnly("org.apache.commons:commons-compress:1.27.1")
    compileOnly("org.tukaani:xz:1.10")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.jar {
    archiveBaseName.set("customdisc")
}
