plugins {
    java
    id("com.gradleup.shadow") version "8.3.0"
}

group = "me.usainsrht.basiceconomy"
version = "1.1"

repositories {
    mavenLocal()
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://jitpack.io")
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
    maven("https://repo.codemc.io/repository/creatorfromhell/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.20.6-R0.1-SNAPSHOT")
    compileOnly("com.github.MilkBowl:VaultAPI:1.7")
    compileOnly("net.milkbowl.vault:VaultUnlockedAPI:2.20")
    compileOnly("me.clip:placeholderapi:2.11.5")
    compileOnly("io.github.miniplaceholders:miniplaceholders-api:3.0.1")
    compileOnly("me.usainsrht:SCChat:1.5.3")
    compileOnly("net.luckperms:api:5.4")
    compileOnly("me.usainsrht:upexer-connect-api:1.0.0")
    compileOnly("org.mongodb:mongodb-driver-sync:5.0.0")
    
    // bStats
    implementation("org.bstats:bstats-bukkit:3.0.2")
    
    // Jedis for Redis sync
    compileOnly("redis.clients:jedis:5.1.2")
    
    // HikariCP for SQL
    compileOnly("com.zaxxer:HikariCP:5.1.0")

    testImplementation("io.papermc.paper:paper-api:1.20.6-R0.1-SNAPSHOT")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("com.h2database:h2:2.2.224")
    testImplementation("com.zaxxer:HikariCP:5.1.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

tasks {
    test {
        useJUnitPlatform()
    }

    processResources {
        val props = mapOf("version" to version, "project" to mapOf("version" to version))
        inputs.properties(props)
        filteringCharset = "UTF-8"
        filesMatching(listOf("paper-plugin.yml", "plugin.yml")) {
            expand(props)
        }
    }

    jar {
        archiveClassifier.set("original")
    }

    shadowJar {
        relocate("org.bstats", "me.usainsrht.basiceconomy.lib.bstats")
        archiveClassifier.set("")

        providers.environmentVariable("PLUGINS_DIR").orNull?.let {
            destinationDirectory.set(file(it))
        }
    }

    build {
        dependsOn(shadowJar)
    }

    compileJava {
        options.encoding = "UTF-8"
        options.release.set(21)
    }
}
