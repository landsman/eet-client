# Development

`make build` checks formatting, compiles with Error Prone and NullAway, runs the tests and checks the declared
dependencies; `make` lists the rest. The tests read the official schema and sample requests from [spec/](../spec)
and verify real playground answers recorded there.

`make live-test` sends three made-up sales to the state's playground with its shared test certificate, which
stores nothing. The playground answers only some networks: a Czech one got through, a cloud CI runner did not,
so CI does not run it.

[llms.txt](../llms.txt) is the setup and the mistakes to avoid, for a coding assistant adding the library to a
project; keep it in step with the docs.

A release is a tag `vX.Y.Z` on `main`, which [release.yml](../.github/workflows/release.yml) builds, tests, signs
and publishes to Maven Central (`gh run watch` follows it; the job waits until the Portal has validated the jar, and Central publishes it minutes later).
**Central is immutable**: a version, once published, can never be replaced or deleted, and the next fix is the next
tag. A `-rc` tag (`v0.5.0-rc1`) tries the pipeline without taking a real version number. `make publish` is what the
workflow runs, and is not the intended way to release.

Up to 0.4.0 releases went to GitHub Packages, and stay there; from 0.5.0 on only Central has them.

### Maven Central, set up once

None of this is in code, so it is written down here. The `cz.insuit` namespace on the
[Central Portal](https://central.sonatype.com/) and the release signing key are shared with the other `cz.insuit`
libraries, so only the four repository secrets are new. The Portal user token and the key with its passphrase are
in 1Password:

```sh
gh secret set MAVEN_CENTRAL_TOKEN_USERNAME -R landsman/eet-client
gh secret set MAVEN_CENTRAL_TOKEN_PASSWORD -R landsman/eet-client
gpg --armor --export-secret-keys <key id> | gh secret set SIGNING_KEY -R landsman/eet-client
gh secret set SIGNING_KEY_PASSWORD -R landsman/eet-client
```

Without the signing key the build still publishes to `~/.m2` (`make publish-local`), unsigned; Central refuses an
unsigned upload, so a release without the secrets fails at the Portal's validation, before anything is public.

`make scripts-test` shellchecks the scripts under `cli/` and runs their tests. `make spec-check` compares
[spec/](../spec) with what eet.gov.cz publishes today; the weekly
[spec workflow](../.github/workflows/spec.yml) runs the same and opens an issue when a file changed.
