plugins {
    `java-library`
    `maven-publish`
    signing
}
group = "com.kitechsoftware"
version = "0.1.0"
repositories { mavenCentral() }
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
    withJavadocJar()
}
dependencies {
    api("com.fasterxml.jackson.core:jackson-databind:2.19.2")
    implementation("com.google.re2j:re2j:1.7")
    implementation("com.networknt:json-schema-validator:1.5.9")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
            artifactId = "kivo-java"
            pom {
                developers {
                    developer {
                        id.set("kitechsoftware")
                        name.set("KiTech Software")
                        url.set("https://github.com/KiTechSoftware")
                    }
                }
                scm {
                    url.set("https://github.com/KiTechSoftware/kivo-lib-java")
                    connection.set("scm:git:https://github.com/KiTechSoftware/kivo-lib-java.git")
                }
                name.set("Kivo for Java")
                description.set("Java implementation of Kivo 1.0")
                url.set("https://github.com/KiTechSoftware/kivo-lib-java")
                licenses { license { name.set("Apache License, Version 2.0"); url.set("https://www.apache.org/licenses/LICENSE-2.0") } }
            }
        }
    }
}

publishing {
    repositories {
        maven {
            name = "staging"
            url = uri(layout.buildDirectory.dir("staging-repo"))
        }
    }
}

if (System.getenv("SIGNING_KEY") != null) {
    signing {
        useInMemoryPgpKeys(System.getenv("SIGNING_KEY"), System.getenv("SIGNING_PASSWORD"))
        sign(publishing.publications["mavenJava"])
    }
}

tasks.jar { from("LICENSE") { into("META-INF") } }
