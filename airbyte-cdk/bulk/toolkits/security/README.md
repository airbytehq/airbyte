# Security toolkit

`io.airbyte.bulk-cdk:bulk-cdk-toolkit-security` is the place for security code that Bulk CDK sources and destinations share, such as TLS certificate handling, host checks and the connection rules for Airbyte Cloud, together with the test fixtures for that code.

The toolkit depends on `bulk-cdk-core-base` only. It does not depend on `bulk-cdk-core-extract` or `bulk-cdk-core-load`, so a source and a destination can use the same release. It has its own version, in [`version.properties`](version.properties), and its own [changelog](changelog.md).

Version 0.1.0 contains the module and its release process. Its code is `SecurityToolkit.version`, which tells which release of the toolkit is on the classpath, and the test fixture `SecurityToolkitAssertions.assertVersionAtLeast`.

## Connectors opt in

A connector uses this toolkit only if the build file of that connector lists it. A release of the toolkit changes nothing for a connector that does not list it, and nothing for a connector that lists an older version.

Three rules keep it that way:

1. **No other CDK module depends on the toolkit.** The cores and the other toolkits must not declare it in a configuration that their consumers see. `airbyte-cdk/bulk/build.gradle` fails the build if one does.
2. **Nothing in the toolkit acts only because the jar is on the classpath.** A Micronaut bean is allowed if nothing uses it until the code of the connector injects it or refers to it. Do not add any of these:
   - a bean that Micronaut creates or selects without such a reference: `@Context` and other eager beans, `@Replaces` or `@Primary` beans, event listeners, and beans of a type that the cores inject as a list or as an optional value;
   - a `META-INF/services` provider, for example a JDBC driver or a `java.security.Provider`;
   - code that changes the state of the JVM when a class loads, for example the default `SSLContext`, the list of security providers or a system property.
3. **A connector asks for one version.** The version is part of the `toolkits` entry, and only a change to the build file of the connector moves it.

## Add the toolkit to a connector

Add the toolkit and its version to `toolkits`:

```groovy
airbyteBulkConnector {
    core = 'extract'
    toolkits = ['extract-jdbc', 'security:0.1.0']
}
```

In a `build.gradle.kts` file, write `toolkits = listOf("load-db", "security:0.1.0")`.

The version is required. An entry without a version, `'security'`, stops the build with a message, because the toolkit does not share the version of the core.

The entry adds the toolkit to the main code of the connector and adds the test fixtures of the toolkit to the `test`, `testFixtures`, `integrationTest` and `integrationTestLegacy` source sets. A connector in the `airbyte-enterprise` repository adds the toolkit the same way.

### What the toolkit requires from the connector

Each release of the toolkit declares one version of `bulk-cdk-core-base`:

| Toolkit | `bulk-cdk-core-base` |
| --- | --- |
| 0.1.0 | 1.1.0 |

Gradle selects the newest version that any dependency of the connector asks for. If the core of the connector was built against an older base, the connector compiles and runs with the base version in this table, not with the older one. Before you add the toolkit to such a connector, read the [base changelog](../../core/base/changelog.md) for breaking changes between the two versions. If one affects the core or the connector, upgrade `cdkVersion` first.

The toolkit also exports the same platforms (BOMs) as the other CDK modules: Kotlin, kotlinx-coroutines, Jackson, Micronaut, JUnit, SLF4J, Log4j and Testcontainers. A connector on a core that was built with Kotlin 2.0.x must upgrade its core before it adds the toolkit.

### Upgrade the toolkit in a connector

`./gradlew :airbyte-integrations:connectors:<connector>:upgradeCdk`, without `--cdkVersion`, sets `cdkVersion` to the core version in the checkout and also rewrites each `'name:version'` entry in `toolkits` to the toolkit version in the checkout. With `--cdkVersion=<version>`, the task changes `cdkVersion` only; change the toolkit version by hand.

### Build a connector against the toolkit in the checkout

Set `cdkVersion=local` in the `gradle.properties` file of the connector. The connector then builds against every CDK module in the checkout: the core, the base and each toolkit, also a toolkit with a version in its entry. The version in `'security:0.1.0'` has no effect in this mode. Do not merge `cdkVersion=local`.

## The base version

`pinnedBaseVersion` in [`build.gradle`](build.gradle) is the version of `bulk-cdk-core-base` that the toolkit is built against and that the published toolkit declares.

- It must be a published version of the base, never a version that exists only on a branch.
- The dependency is written as Maven coordinates with this version, not as `project(...)`. The published metadata thus contains this version, whatever `core/base/version.properties` contains when the toolkit is published.
- It is an `api` dependency, so that Gradle selects at least this base version in the connector.
- The task `verifyPublishedBaseVersion` reads the generated POM and Gradle module metadata and fails if a dependency on the base has a different version. `check` and each publish task depend on it.

To use a newer base: wait until that base version is published, change `pinnedBaseVersion`, add a row to the table above, and release a new version of the toolkit.

### Test against the base in the checkout

A change to the base can break the toolkit before a base release exists. This command builds and tests the toolkit against `core/base` as it is in the checkout:

```bash
./gradlew :airbyte-cdk:bulk:toolkits:bulk-cdk-toolkit-security:check -PsecurityToolkitBaseFromSource
```

The workflow [`java-bulk-cdk-security-tests.yml`](../../../../.github/workflows/java-bulk-cdk-security-tests.yml) runs it on each pull request that changes the toolkit or `core/base`, after the build against the pinned base. Publish tasks fail when this property is set.

## Build

```bash
# Compile, run the tests and SpotBugs, and check the published metadata.
./gradlew :airbyte-cdk:bulk:securityCdkBuild

# The same with warnings as errors, as in CI.
CI=true ./gradlew :airbyte-cdk:bulk:securityCdkBuild --rerun-tasks
```

## Release

1. Change the code.
2. Increase the version in `version.properties`. Before 1.0.0, increase the minor version for a change that breaks the API and the patch version for all other changes.
3. Add an entry at the top of `changelog.md`. The `Changelog Update Check` workflow fails a pull request that changes `version.properties` without `changelog.md`.
4. Merge the pull request. The workflow [`java-bulk-cdk-security-publish.yml`](../../../../.github/workflows/java-bulk-cdk-security-publish.yml) runs on each push to `master` that changes a file in this directory. It runs `checkSecurityVersion`, `securityCdkBuild` and `securityCdkPublish`.

`checkSecurityVersion` fails if the version is already in the Maven repository. A merged change to this directory that does not increase the version therefore fails the publish workflow and publishes nothing.

A release of the toolkit does not release the base, the extract core or the load core, and a release of one of those does not release the toolkit.
