# Usage

```gradle
repositories {
    maven {
        url = uri("https://maven.pkg.github.com/code-lime/org.lime.core")
    }
}

dependencies {
    implementation 'org.lime:core:1.0'
}
```

## Configuration overrides

On Paper, Fabric and Velocity, every `@RequireConfig` binding reads environment
variables after applying file defaults. Join the full `instance.id()`, the path
relative to the module's data folder (without `.json`), the `part` segments and
the JSON field names with `__`. Uppercase each segment and replace dots and
hyphens with underscores. The reload alias `key` is not part of the name.

For example, given the module `org.lime.rime.utility` and
`@RequireConfig(path = {"pillars", "game"}, part = {"states", "setup"})`,
the following overrides `states.setup.min_center_radius` in `pillars/game.json`:

```sh
export ORG_LIME_RIME_UTILITY__PILLARS__GAME__STATES__SETUP__MIN_CENTER_RADIUS=25
```

Use plain text for strings, numbers and booleans (`true` or `false`), or JSON
for an entire object or array. For a field whose current value is `null`, quote
text that looks like an object or array as a JSON string, e.g. `'"{name}"'`.
Overrides target existing JSON fields, including defaults. To add new map keys,
replace the map with a JSON object. A more specific key overrides a field in
that object. Arrays are replaced as a whole; indices are not supported.

When reading a `part`, only overrides for its ancestors and its own subtree
apply. If a parent override omits the requested section, the section starts
from its defaults and still accepts its own overrides. The usual Gson adapters
then deserialize the result.

Reading or reloading a config does not write overrides to disk.
`ConfigAccess.save(value)` writes the supplied value as-is, so saving the
effective configuration can persist environment values, including secrets.
The next file read reapplies the overrides.

## Gradle scripts

Release and alpha versions of the shared Gradle scripts are published through
GitHub Pages. Pin a version for reproducible builds:

```gradle
apply from: 'https://code-lime.github.io/org.lime.core/3.1.5/global.gradle'
apply from: 'https://code-lime.github.io/org.lime.core/3.1.5/version.gradle'
```

`ghcr.gradle` provides Docker-free Maven repository transport through an OCI
registry. Apply a released version of the script, then bind existing Maven
publications and register repositories:

```gradle
apply from: 'https://code-lime.github.io/org.lime.core/<version>/ghcr.gradle'

publishing {
    publications {
        library(MavenPublication) {
            from components.java
        }
    }
}

ghcr.mavenPublication(publishing.publications.library) {
    image = 'ghcr.io/owner/library-maven'
    diagnosticTag = providers.environmentVariable('GITHUB_RUN_ID')
            .map { "run-${it}" }
    source = 'https://github.com/owner/library'
    revision = providers.environmentVariable('GITHUB_SHA')
    created = providers.environmentVariable('SOURCE_DATE_EPOCH')
            .map { java.time.Instant.ofEpochSecond(it.toLong()).toString() }
    credentials {
        username = providers.environmentVariable('GHCR_USERNAME')
        password = providers.environmentVariable('GHCR_TOKEN')
    }
}

ghcr.mavenRepository('library') {
    image = 'ghcr.io/owner/library-maven'
    tag = providers.gradleProperty('versionLibrary')
    destinationDirectory = layout.projectDirectory.dir('.gradle/library-maven')
    group = 'org.example'
    module = 'library'
    credentials {
        username = providers.environmentVariable('GHCR_USERNAME')
        password = providers.environmentVariable('GHCR_TOKEN')
    }
}
```

Push and pull tasks are named `ghcrPushLibrary` and `ghcrPullLibrary`.
The standard `publish` task also depends on each registered GHCR push.
Repository hydration runs automatically before Gradle resolves the configured
module. The plugin never reads environment variables itself: credentials are
optional explicit values and omission delegates to anonymous access or the
local ORAS credential store. `source` and `revision` are required publication
annotations. The local destination must be inside the current Gradle build
root. With `--offline`, the pull succeeds only when both its marker and Maven
layout are already valid. Credentials are never Gradle task inputs and are not
written to the staging layout or hydrated repository marker.
