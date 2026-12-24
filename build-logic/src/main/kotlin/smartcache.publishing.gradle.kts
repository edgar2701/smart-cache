// SPDX-License-Identifier: Apache-2.0
// Publication of the module (PLAN §7, task 9): coordinates, sources and documentation jars, POM, signatures and the
// bundle that is uploaded by hand to the Central Portal. The only repository is a local directory under build/: no task
// can upload anything.

plugins {
    `java-library`
    `maven-publish`
    signing
}

group = property("smartcache.group") as String
version = property("smartcache.version") as String

val projectUrl = property("smartcache.pom.url") as String
val licenseUrl = property("smartcache.pom.licenseUrl") as String
val developerScm = property("smartcache.pom.developerConnection") as String

// build/release, or another directory for the test of the bundle, which must not touch a real one.
val releaseDirectory =
    providers
        .gradleProperty("smartcache.releaseDirectory")
        .map { rootProject.layout.projectDirectory.dir(it) }
        .orElse(rootProject.layout.buildDirectory.dir("release"))
val stagingDirectory = releaseDirectory.map { it.dir("repository") }
val bundleName = "${project.name}-$version-bundle.zip"

java {
    withSourcesJar()
}

// There is no generated API documentation (it would need a new dependency). Central requires the jar, so it says where
// the documentation is: the KDoc is in the sources jar.
val javadocJar = tasks.register<Jar>("javadocJar") {
    description = "Builds the documentation jar that Maven Central requires."
    archiveClassifier.set("javadoc")
    val text =
        """
        |${project.name} $version
        |
        |This artifact has no generated API documentation. The API is documented with KDoc in the sources jar
        |(${project.name}-$version-sources.jar), and the README of the repository explains how to use it:
        |$projectUrl
        |
        """.trimMargin()
    from(resources.text.fromString(text)) { rename { "README.txt" } }
}

tasks.withType<Jar>().configureEach {
    metaInf {
        from(rootProject.file("LICENSE"))
        from(rootProject.file("NOTICE"))
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifact(javadocJar)
            pom {
                name.set(project.name)
                description.set(
                    "Cache library for Kotlin and Java with a local, a remote (Valkey) and a tiered mode, " +
                        "over one source of truth.",
                )
                url.set(projectUrl)
                licenses {
                    license {
                        name.set("Apache-2.0")
                        url.set(licenseUrl)
                    }
                }
                developers {
                    developer {
                        id.set("edgar2701")
                        name.set("Edgar")
                        email.set("12528422+edgar2701@users.noreply.github.com")
                    }
                }
                scm {
                    connection.set("scm:git:$projectUrl.git")
                    developerConnection.set(developerScm)
                    url.set(projectUrl)
                }
            }
        }
    }
    repositories {
        maven {
            name = "releaseStaging"
            url = uri(stagingDirectory)
        }
    }
}

// Signing uses the gpg command and gpg-agent: the private key and its passphrase never come near the repository.
// Without signing.gnupg.keyName nothing is signed, so the build and the local publication need no key.
val signingKeyName = providers.gradleProperty("signing.gnupg.keyName").orNull?.takeIf { it.isNotBlank() }

if (signingKeyName != null) {
    if (!hasProperty("signing.gnupg.executable")) extra["signing.gnupg.executable"] = "gpg"
    signing {
        useGpgCmd()
        sign(publishing.publications["maven"])
    }
}

// Gradle only sees the name of the key, and the same name can mean another key: a signature is never reused.
tasks.withType<Sign>().configureEach {
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
}

// Every publication to the staging directory starts from nothing, so no file of an earlier run ends up in the bundle.
val cleanReleaseStaging = tasks.register<Delete>("cleanReleaseStaging") {
    delete(stagingDirectory, releaseDirectory.map { it.file(bundleName) })
}

tasks.withType<PublishToMavenRepository>().configureEach {
    dependsOn(cleanReleaseStaging)
}

val releaseBundle = tasks.register<Zip>("releaseBundle") {
    description = "Builds and signs the bundle to upload to the Central Portal. Needs -Psigning.gnupg.keyName."
    group = "publishing"
    dependsOn("publishMavenPublicationToReleaseStagingRepository")
    destinationDirectory.set(releaseDirectory)
    archiveFileName.set(bundleName)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    // The version directory only: maven-metadata.xml, next to it, has no POM and Central rejects it. Central needs
    // md5 and sha1 of every file, and no checksums of the signatures.
    val artifacts = "**/${project.version}/*"
    from(stagingDirectory) {
        include(artifacts)
        exclude("**/*.asc.*", "**/*.sha256", "**/*.sha512")
    }
    val published = fileTree(stagingDirectory) {
        include(artifacts)
        exclude("**/*.asc*", "**/*.md5", "**/*.sha1", "**/*.sha256", "**/*.sha512")
    }
    val keyGiven = signingKeyName != null
    doFirst {
        if (!keyGiven) throw GradleException("releaseBundle needs -Psigning.gnupg.keyName=<fingerprint>!")
        val missing =
            published.files.flatMap { file ->
                listOf("asc", "md5", "sha1").map { File("${file.path}.$it") }.filterNot { it.isFile }
            }
        if (published.isEmpty || missing.isNotEmpty()) throw GradleException("Incomplete release: $missing")
    }
}
