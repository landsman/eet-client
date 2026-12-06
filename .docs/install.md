# Installing

On [Maven Central](https://central.sonatype.com/artifact/cz.insuit/eet-client), so no repository block or token is
needed:

```kotlin
// build.gradle.kts
dependencies {
    implementation("cz.insuit:eet-client:0.5.0")
}
```

<details><summary>Maven</summary>

```xml
<dependency>
    <groupId>cz.insuit</groupId>
    <artifactId>eet-client</artifactId>
    <version>0.5.0</version>
</dependency>
```

</details>

0.4.0 and earlier are only on this repository's
[GitHub Packages](https://github.com/landsman?tab=packages&repo_name=eet-client), which asks for a token with the
`read:packages` scope even for a public package. The
[previous version of this page](https://github.com/landsman/eet-client/blob/84aea04/.docs/install.md) shows the
repository block that needs.

Only tagged releases are published. `make publish-local` in a checkout installs the next snapshot into `~/.m2`,
where `mavenLocal()` finds it.

## With a coding assistant

Paste this into it:

```text
Add the EET 2.0 client to this Java or Kotlin project.

1. Read https://github.com/landsman/eet-client/blob/main/llms.txt and https://github.com/landsman/eet-client/blob/main/.docs/usage.md first. Do not guess the API.
2. Dependency: cz.insuit:eet-client:0.5.0 from Maven Central, as https://github.com/landsman/eet-client/blob/main/.docs/install.md shows.
3. Certificate: each taxpayer's .p12 and its password are stored encrypted, never in the repository; load them with Signer.fromPkcs12.
4. Code: one EetClient per certificate, Environment.PLAYGROUND until I say production. Amounts are haléře as long.
5. Persist every Submission and its Result in the same transaction as the sale. An Uncertain result is queued in the
   database and sent again with submission.resend() until it is Accepted; nothing is retried in memory.
```
