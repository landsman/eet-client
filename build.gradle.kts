import com.vanniktech.maven.publish.DeploymentValidation
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

plugins {
    `java-library`
    id("com.diffplug.spotless") version "8.12.0"
    id("com.autonomousapps.dependency-analysis") version "3.21.0"
    id("net.ltgt.errorprone") version "5.2.0"
    id("com.vanniktech.maven.publish") version "0.37.0"
}

// Compiled once, for Java 8, on whatever JDK runs Gradle; the tests run on the JDK -PtestsJdk names, so CI's
// matrix checks the jar on each JDK it supports. Without it they run on Gradle's own.
val testsJdk = providers.gradleProperty("testsJdk")

// A tag vX.Y.Z releases X.Y.Z (-PreleaseVersion, set by `make publish`); anything else is the next snapshot.
val releaseVersion = providers.gradleProperty("releaseVersion").orElse("0.5.0-SNAPSHOT")

group = "cz.insuit"
version = releaseVersion.get()

repositories {
    mavenCentral()
}

// Built on any current JDK, usable from Java 8. As -source and -target, not --release 8: under release 8 javac warns
// that jspecify's @NullMarked targets ElementType.MODULE, no flag silences it, and -Werror would fail every build.
// checkJava8Api does what --release 8 would have, and the module metadata still tells Gradle callers 8.
java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    if (testsJdk.isPresent) {
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(testsJdk.get()) }
    }
}

// What ships is held to the strictest checks: every warning fails, and the JSpecify annotations are enforced by
// NullAway rather than left as documentation.
tasks.withType<JavaCompile>().configureEach {
    // -options: a current javac warns that source 8 is obsolete and that no Java 8 boot class path is set.
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing,-options", "-Werror"))
    options.errorprone {
        check("NullAway", CheckSeverity.ERROR)
        option("NullAway:JSpecifyMode", "true")
        option("NullAway:OnlyNullMarked", "true")
    }
}

tasks.withType<Javadoc>().configureEach {
    // A comment on every accessor would only repeat its name; broken links still fail.
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
    // JDK 23+ bundles about 4 MB of DejaVu fonts into every javadoc jar, which counts against Central's monthly
    // release size; the browser's own fonts read the same.
    (options as StandardJavadocDocletOptions).addBooleanOption("-no-fonts", true)
}

description = "A client for EET 2.0, the Czech electronic sales registration"

dependencies {
    // Nullability annotations are part of the API, so Kotlin callers see String and String? correctly.
    // SOAP, XML signatures, PKCS#12 and HTTP come with the JDK; JSON, for the CA's renewal API, does not. Only the
    // streaming core, so a caller on Jackson 3 or none gets one small jar and no ObjectMapper of ours.
    api("org.jspecify:jspecify:1.0.1")
    implementation("com.fasterxml.jackson.core:jackson-core:2.23.0")

    // JUnit 6 needs Java 17, and the tests run on 8.
    testImplementation(platform("org.junit:junit-bom:5.14.5"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.jar {
    // Pinned, so a JPMS caller's `requires` does not change with the jar's file name.
    manifest { attributes("Automatic-Module-Name" to "cz.insuit.eet") }
}

// The official WSDL, schema and sample requests live in spec/ at the root, outside any source set, so the tests
// read them from there rather than from a copy that could drift.
val spec = layout.projectDirectory.dir("spec")

// A signing key for the tests, made by keytool at build time, so no private key is ever committed. CN is a
// playground EIČ, as a real cash register certificate carries the taxpayer's; the organizationIdentifier lets it
// stand in for the tax office's certificate when a test signs a response.
val testKeystore = layout.buildDirectory.file("test-keystore/test.p12")
val makeTestKeystore =
    tasks.register<Exec>("makeTestKeystore") {
        description = "Generates the PKCS#12 signing key the tests use."
        val out = testKeystore.get().asFile
        outputs.file(out)
        doFirst {
            out.parentFile.mkdirs()
            out.delete()
        }
        // The keytool of the JDK running Gradle, which every build has.
        commandLine(
            File(System.getProperty("java.home"), "bin/keytool").absolutePath,
            "-genkeypair",
            "-keystore",
            out.absolutePath,
            "-storetype",
            "PKCS12",
            "-storepass",
            "test-password",
            "-alias",
            "eet",
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-sigalg",
            "SHA256withRSA",
            "-validity",
            "3650",
            "-dname",
            "CN=CZ00000019, OID.2.5.4.97=NTRCZ-72080043, C=CZ",
        )
    }

// The live playground test sends one made-up sale to the state's playground, which only answers some networks; it
// runs only with -Plive (make live-test), never in make build.
val live = providers.gradleProperty("live").isPresent

tasks.test {
    dependsOn(makeTestKeystore)
    // Read through system properties, which Gradle does not look inside: a changed spec file reruns the tests.
    inputs.dir(spec).withPropertyName("spec")
    systemProperty("eet.spec", spec.asFile.absolutePath)
    systemProperty("eet.testKeystore", testKeystore.get().asFile.absolutePath)
    systemProperty(
        "eet.playground",
        layout.projectDirectory
            .dir(".cache/playground")
            .asFile.absolutePath,
    )
    useJUnitPlatform { if (!live) excludeTags("live") }
}

// Trivy reads Gradle only through gradle.lockfile. Only what ships is locked.
configurations.named("runtimeClasspath") {
    resolutionStrategy.activateDependencyLocking()
}

// Nothing else in the build resolves runtimeClasspath, so a stale lockfile would pass and Trivy would scan
// versions that do not ship. Resolving it here fails the build on any drift; `make lock` rewrites the file.
val verifyLocks =
    tasks.register("verifyLocks") {
        description = "Fails when gradle.lockfile no longer matches the runtime classpath."
        group = "verification"
        inputs.files(configurations.runtimeClasspath)
        doLast {}
    }

// The main code compiled once more with --release 8, which knows only the Java 8 API: a call 8 lacks fails here,
// before a caller on 8 hits it as a NoSuchMethodError. No -Werror and no Error Prone, compileJava has both; this
// one would fail on the MODULE warning above. It checks the source, not the bytecode that ships: compileJava links
// against the JDK it runs on, so ByteBuffer.flip() and the other Buffer methods Java 9 made covariant compile to
// signatures 8 lacks. Only the tests on JDK 8 catch that.
val checkJava8Api =
    tasks.register<JavaCompile>("checkJava8Api") {
        description = "Fails when the main code uses an API Java 8 does not have."
        group = "verification"
        source = sourceSets.main.get().java
        classpath = sourceSets.main.get().compileClasspath
        destinationDirectory = layout.buildDirectory.dir("java8-api")
        options.release = 8
        options.compilerArgs = listOf("-Xlint:-options")
        options.errorprone.enabled = false
    }

tasks.check {
    dependsOn(verifyLocks, checkJava8Api)
}

dependencies {
    "errorprone"("com.google.errorprone:error_prone_core:2.53.0")
    "errorprone"("com.uber.nullaway:nullaway:0.14.4")
}

// Published to Maven Central through the Central Portal; .docs/development.md says how a release is cut.
mavenPublishing {
    // Released as soon as the Portal has validated it: the tag was the decision. The job waits for validation, not
    // for publishing: publishing once took Central longer than the plugin's 15 minutes and turned a good release
    // red. A refused deployment still fails the run.
    publishToMavenCentral(automaticRelease = true, validateDeployment = DeploymentValidation.VALIDATED)
    // Central refuses unsigned artifacts. The key comes from the environment (.docs/development.md); without one,
    // publishToMavenLocal still works, unsigned.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }
    pom {
        name = project.name
        description = project.description
        url = "https://github.com/landsman/eet-client"
        licenses {
            license {
                name = "Apache License 2.0"
                url = "https://www.apache.org/licenses/LICENSE-2.0"
            }
        }
        developers {
            developer {
                id = "landsman"
                name = "Michal Landsman"
                url = "https://www.insuit.cz"
            }
        }
        scm {
            url = "https://github.com/landsman/eet-client"
            connection = "scm:git:https://github.com/landsman/eet-client.git"
            developerConnection = "scm:git:ssh://git@github.com/landsman/eet-client.git"
        }
    }
}

// make build fails on a dependency the library declares and does not use, or uses without declaring: the first ships
// in the POM to every caller for nothing, the second breaks the day the dependency that brought it drops it.
dependencyAnalysis {
    structure {
        // junit-jupiter is the aggregate that brings the engine; the advice to declare -api instead would leave the
        // tests compiling and none of them running.
        bundle("junit-jupiter") { includeGroup("org.junit.jupiter") }
    }
    issues { all { onAny { severity("fail") } } }
}

spotless {
    java {
        target("src/**/*.java")
        palantirJavaFormat("2.103.0")
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint()
    }
}
