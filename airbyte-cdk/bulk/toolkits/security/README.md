# Security toolkit

`io.airbyte.bulk-cdk:bulk-cdk-toolkit-security` is the place for security code that Bulk CDK sources and destinations share, together with the test fixtures for that code.

The toolkit depends on `bulk-cdk-core-base` only. It does not depend on `bulk-cdk-core-extract` or `bulk-cdk-core-load`, so a source and a destination can use the same release. It has its own version, in [`version.properties`](version.properties), and its own [changelog](changelog.md).

Version 0.1.0 contains these components:

| Component | Package | What it does |
| --- | --- | --- |
| [Certificate material](#certificate-material) | `io.airbyte.cdk.security.pem`, `io.airbyte.cdk.security.material` | Turns pasted PEM certificates and keys into what a driver takes: a key store in memory, or an owner-only file |
| [Host check](#host-check) | `io.airbyte.cdk.security.host` | On Airbyte Cloud, gives a clear message for a local address or a URL in the `Host` setting |
| [Cloud connection policy](#cloud-connection-policy) | `io.airbyte.cdk.security.policy` | On Airbyte Cloud, requires an encrypted connection or an SSH tunnel |
| [Test fixtures](#test-fixtures) | `io.airbyte.cdk.security.certs`, `io.airbyte.cdk.security.fixtures` | A certificate authority for tests, and database servers with TLS settings that a test can change |
| [Conformance suite](#conformance-suite) | `io.airbyte.cdk.security.conformance` | One test suite for the encryption modes of a database, which its source and its destination both run |

The toolkit contains functions that a connector calls. It contains no specification classes, no mapping from an encryption mode to driver properties, no driver and no SSH code. Those stay in the connector or in the base.

## Connectors opt in

A connector uses this toolkit only if the build file of that connector lists it. A release of the toolkit changes nothing for a connector that does not list it, and nothing for a connector that lists an older version. A connector that lists it gets a behavior only from the functions that it calls.

These rules keep it that way:

1. **No other CDK module depends on the toolkit.** The cores and the other toolkits must not declare it in a configuration that their consumers see. `airbyte-cdk/bulk/build.gradle` fails the build if one does.
2. **Nothing in the toolkit acts because the jar is on the classpath.** The tests `NoAmbientBehaviourTest` and `SshBoundaryTest` read the compiled classes and the resources of the main code and of the test fixtures, and fail if one of these is present:
   - a dependency injection annotation or type, from `jakarta.inject`, `javax.inject` or the Micronaut packages `io.micronaut.context.annotation`, `io.micronaut.runtime.event.annotation` and `io.micronaut.inject`. The toolkit has no bean, no `@Singleton` and no `@Factory`, and no bean definition is generated for it;
   - a `META-INF/services` entry or a `META-INF/micronaut` resource;
   - a change to the state of the JVM: a system property (set with `System.setProperty`, or through the object that `System.getProperties()` returns), a security property, a registered security provider, a default `SSLContext`, socket factory or host name verifier, or a replaced standard stream (`System.setOut`, `System.setErr`, `System.setIn`);
   - a process that the toolkit starts, or a file that it leaves for `File.deleteOnExit`;
   - a reference to the SSH client library, or a reference to the SSH package of the base outside the file `CloudConnectionPolicy.kt`, which defines `isTunnel()`.

   The tests read the references of each class file. They find a call and a function reference, and they do not find a call that is made through reflection.

   The rule has one exception, and `NoAmbientBehaviourTest` names it: the class `StandardStreams` of the test fixtures calls `System.setOut` and `System.setErr`. The conformance suite uses it to collect what a connector writes to the standard streams during one call of a harness, and it puts the earlier streams back when the call ends. The test allows these two calls in this one class of the test fixtures and nothing else. The main code has no exception.
3. **The toolkit has no driver.** Its dependencies are `bulk-cdk-core-base` and BouncyCastle. It has no JDBC driver and no database client, and it returns values, never a connection or a data source. The fixtures start their servers with Testcontainers `GenericContainer` only; the test connects with the driver of the connector. The tests of the toolkit itself use two JDBC drivers. They are test dependencies and are not part of what is published.
4. **A connector asks for one version.** The version is part of the `toolkits` entry, and only a change to the build file of the connector moves it.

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

Gradle selects the newest version that any dependency of the connector asks for. If the core of the connector was built against an older base, the connector compiles and runs with the base version in this table, not with the older one. The next section says which cores that fits.

The toolkit also exports the same platforms (BOMs) as the other CDK modules: Kotlin, kotlinx-coroutines, Jackson, Micronaut, JUnit, SLF4J, Log4j and Testcontainers. A connector on a core that was built with Kotlin 2.0.x must upgrade its core before it adds the toolkit.

At run time the toolkit needs `bcprov-jdk18on` and `bcpkix-jdk18on` 1.86, the BouncyCastle version that the base constrains. It uses BouncyCastle as an object and does not register it as a security provider.

### Which core versions can adopt this toolkit

Listing the toolkit raises `bulk-cdk-core-base` of the connector to the base of the toolkit: 1.1.0 for toolkit 0.1.0. The core and the other toolkits of the connector stay at `cdkVersion`. Their jars were compiled against the base of their own release, and in the connector they now run with the newer base. That works as long as no function that they call changed between the two base versions.

The build does not check this. A connector whose core does not fit the newer base compiles, because only the code of the connector is compiled again, and fails when it runs.

| Core at `cdkVersion` | Base it was built against | With toolkit 0.1.0 |
| --- | --- | --- |
| extract 1.4.0 and later, load 1.2.6 and later | 1.1.0 | The base stays the same. |
| extract 1.3.0 and 1.3.1 | 1.0.9 | Do not add the toolkit to a connector that uses the `extract-jdbc` toolkit. `JdbcSourceConfiguration` of these versions calls `JdbcUrlParams.parse` with three arguments, and base 1.1.0 has that function with four. The connector compiles, and the call ends with a `NoSuchMethodError` when the connector runs. Upgrade `cdkVersion` to 1.4.0 first. |
| load 1.2.4 | 1.0.9 | The base is raised to 1.1.0. Check as described below. |
| extract 1.1.20 to 1.2.7, load 1.1.6 to 1.2.3 | 1.0.6 to 1.0.8 | The base is raised to 1.1.0. Check as described below. |
| Earlier cores | Before 1.0.6 | Upgrade `cdkVersion` first: these cores were built with Kotlin 2.0.x (see the section above). |

To check a connector whose base is raised:

1. Add the toolkit to `toolkits` and ask Gradle which base the connector gets:

   ```bash
   ./gradlew :airbyte-integrations:connectors:<connector>:dependencyInsight \
       --dependency bulk-cdk-core-base --configuration runtimeClasspath
   ```

   A line such as `io.airbyte.bulk-cdk:bulk-cdk-core-base:1.0.8 -> 1.1.0`, with the reason `By conflict resolution: between versions 1.1.0 and 1.0.8`, shows that the base is raised and from which version. Without an arrow the core already uses the base of the toolkit.

2. Read the [base changelog](../../core/base/changelog.md) between the two versions. Each breaking change has a section there. Between 1.0.6 and 1.1.0 it has one: the fourth argument of `JdbcUrlParams.parse`, a function that base 1.0.9 introduced with three arguments.
3. If the core, another toolkit or the connector calls a function that changed, upgrade `cdkVersion` to a core that was built against the base of the toolkit before you add the toolkit. If none does, run the tests of the connector with the toolkit added: they run with the raised base.

The same command with `--dependency micronaut-core` or `--dependency bcprov-jdk18on` shows the other versions that the base brings and that are raised with it.

### Upgrade the toolkit in a connector

`./gradlew :airbyte-integrations:connectors:<connector>:upgradeCdk`, without `--cdkVersion`, sets `cdkVersion` to the core version in the checkout and also rewrites each `'name:version'` entry in `toolkits` to the toolkit version in the checkout. It does not change the same text inside a comment of the build file. With `--cdkVersion=<version>`, the task changes `cdkVersion` only; change the toolkit version by hand.

### Build a connector against the toolkit in the checkout

Set `cdkVersion=local` in the `gradle.properties` file of the connector. The connector then builds against every CDK module in the checkout: the core, the base and each toolkit, also a toolkit with a version in its entry. The version in `'security:0.1.0'` has no effect in this mode. Do not merge `cdkVersion=local`.

## Components

A source and a destination call the toolkit in the same way. The examples below show a source that uses the PostgreSQL JDBC driver and a destination that uses the Microsoft JDBC driver for SQL Server; the property names are those of the drivers. The connector decides which settings it has, what they are called, and which driver properties it sets.

### Certificate material

A setting for a certificate or a key takes pasted PEM content. No setting names a file. The toolkit reads the content and gives it to the connector in the form that the driver takes.

- `TrustMaterial.fromPem(pem, setting)` reads the certificates to trust. It uses every certificate of the content, and it refuses content that is not a certificate (see the rules below). `fromPemOrNull` returns `null` for a setting that is not filled in.
- `ClientIdentity.fromPem(certificatePem, certificateSetting, keyPem, keySetting, keyPassphrase, keyPassphraseSetting)` reads a client certificate chain and its private key. The key can be PKCS#8, PKCS#1 or SEC1, encrypted or not, of the algorithms RSA, EC, Ed25519 or DSA. The key must belong to the first certificate, and each certificate of the chain must be signed by the one after it.
- `toKeyStore()` gives a PKCS12 `KeyStore` in memory. `toPemFile()` and `toKeyStoreFile()` write a file for a driver that only takes a path. `toKeyStoreFile()` returns a `KeyStoreFile`: the path, the type `PKCS12`, and the password as a `GeneratedSecret`.
- `PrivateMaterialFiles` owns the files. It has one directory for each process, below `java.io.tmpdir`, with mode 0700; each file has mode 0600. It creates the directory and the files without following a symbolic link, and before it uses the directory again it checks that the path is still a directory of the same owner with access for the owner only. `close()` removes the files and the directory, and a shutdown hook does the same when the JVM exits; after the hook ran, the instance writes nothing. The same content gives the same file again, so a configuration that is built twice does not create two files. `PrivateMaterialFiles.process` is the instance that the functions use by default.
- `PemCertificates.parse` and `PemPrivateKeys.parse` are the readers below these classes, for a connector that needs the certificates or the key as objects.

Rules:

- The `setting` arguments are the titles of the settings as the user sees them. Each error for pasted content is a `ConfigErrorException` whose message starts with such a title and says what the setting expects.
- A file that cannot be written, for example because the temporary directory is full or read-only, is a `SystemErrorException`, not a configuration error: the cause is in the file system of the process and not in a setting. Its message names the kind of the file and has no path.
- No message, log line or `toString()` contains pasted content, a passphrase, a generated password or the content of a file. Only the error for a file that cannot be written has a cause: the `IOException` of the file system.
- The key passphrase decrypts the pasted key and has no other use. The password of a key store file is always generated. `GeneratedSecret.reveal()` returns it; call `reveal()` where the value goes to the driver and do not keep the result.
- A private key leaves memory only inside a key store file with a generated password. `PrivateMaterialFiles.writePrivate` writes other bytes as they are, for a driver that needs the key file itself; the connector owns that decision.
- A certificate setting takes certificates only. With `TrailingContent.REFUSE`, the default, content that is not a certificate is refused wherever it stands: before the first certificate, between two certificates or after the last one. Such content is a PEM block with another label, for example a private key, `PUBLIC KEY`, `CERTIFICATE REQUEST` or `TRUSTED CERTIFICATE`; a `BEGIN` or `END` line that the reader cannot use, for example one that lost a dash when it was pasted or that is not in upper case; and text after the last certificate. Text without such a line, for example a comment, is skipped before the first certificate and between two certificates.
- `TrailingContent.IGNORE_AND_WARN` is for a setting that must continue to accept such values. It uses the certificates up to the first block with another label, or the first marker line, that follows a certificate, and logs one warning that content was not used.
- A passphrase with characters outside ASCII is also tried as its UTF-8 bytes, for the kinds of key encryption in which tools do not agree on the bytes of a passphrase: the encryption of OpenSSL with a `DEK-Info` line, the PKCS#12 schemes, and PBES2 with PBKDF2 and HMAC-SHA1. An encrypted key whose cipher or key derivation the reader does not have is refused with a message that says so, not as a wrong passphrase. So is a key whose scrypt parameters (N, r, p) need more than 64 MiB of memory, which is 128 × r × (N + p) bytes, or more work than N × r × p = 2^22, because the key derivation takes that memory from the heap of the connector and that time from the operation. The parameters that OpenSSL writes by default (N = 16384, r = 8, p = 1) need 16 MiB and a work of 2^17. A key whose iteration count, of PBKDF2 or of a PKCS#12 scheme, is above 10,000,000 is refused in the same way: that is the limit of BouncyCastle 1.86, which derives the key, and a test of the toolkit checks it. OpenSSL writes 2048 iterations by default.

A source, with the PostgreSQL JDBC driver:

```kotlin
val trust: TrustMaterial? = TrustMaterial.fromPemOrNull(pojo.caCertificate, "CA certificate")
trust?.let { jdbcProperties["sslrootcert"] = it.toPemFile().toString() }

if (!pojo.clientCertificate.isNullOrBlank() && !pojo.clientKey.isNullOrBlank()) {
    val identity: ClientIdentity =
        ClientIdentity.fromPem(
            certificatePem = pojo.clientCertificate,
            certificateSetting = "Client certificate",
            keyPem = pojo.clientKey,
            keySetting = "Client key",
            keyPassphrase = pojo.clientKeyPassword?.toCharArray(),
            keyPassphraseSetting = "Client key password",
        )
    // This driver reads a PKCS12 file with the suffix .p12 and the alias "user".
    val store: KeyStoreFile = identity.toKeyStoreFile(alias = "user", suffix = ".p12")
    jdbcProperties["sslkey"] = store.path.toString()
    jdbcProperties["sslpassword"] = store.password.reveal()
}
```

A destination, with the Microsoft JDBC driver for SQL Server:

```kotlin
TrustMaterial.fromPemOrNull(spec.caCertificate, "CA certificate")?.toKeyStoreFile()?.let { store ->
    connectionProperties["trustStore"] = store.path.toString()
    connectionProperties["trustStoreType"] = store.type
    connectionProperties["trustStorePassword"] = store.password.reveal()
}
```

### Host check

`CloudHostCheck.validate(host, tunnelled, featureFlags)` checks the `Host` setting before the connector opens a connection. On Airbyte Cloud (`FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT`) it throws a `ConfigErrorException` in two cases:

- the host is more than a host name: a URL, a path, credentials or a `host:port` pair (`CloudHostCheck.HOST_SYNTAX_MESSAGE`);
- the host is a loopback or unspecified address, such as `localhost`, `127.0.0.1` or `::1`, and the connection has no SSH tunnel (`CloudHostCheck.LOCAL_HOST_MESSAGE`).

In other deployments it does nothing. It does not resolve a host name and does not open a connection. Pass the host as the user typed it. `tunnelled` is `sshTunnel.isTunnel()` for a connector with an SSH tunnel setting, and `false` for a connector without one.

`CloudHostCheck.validateHostSyntax(host, featureFlags, message)` is the first check alone, with a message from the connector, for a connector without a `Port` setting.

```kotlin
CloudHostCheck.validate(pojo.host, tunnelled = sshTunnel.isTunnel(), featureFlags)
```

### Cloud connection policy

On Airbyte Cloud a connection to a database is encrypted, or it goes through an SSH tunnel. `CloudConnectionPolicy.enforce(security, featureFlags)` applies this rule. The connector states the facts in a `ConnectionSecurity`; the toolkit does not read the configuration or the driver properties.

- `encrypted` is `true` when the configuration cannot give an unencrypted connection. Compute it from the driver properties that the connector uses in the end, after the parameters of the user are merged into them. A mode in which the driver can fall back to an unencrypted connection is not encrypted.
- `tunnelled` is `sshTunnel.isTunnel()`. `isTunnel()` is `false` for `null` and for `SshNoTunnelMethod`.
- `tunnelAvailable` is `false` for a connector without an SSH tunnel setting. It selects the message: `CloudConnectionPolicy.MESSAGE` or `CloudConnectionPolicy.MESSAGE_NO_TUNNEL`. `tunnelled = true` together with `tunnelAvailable = false` is a mistake in the connector, and `ConnectionSecurity` refuses it with an `IllegalArgumentException`.
- `encryptedModes` are the names of the encrypting modes of the connector. The message lists them. Pass constants, not values from the configuration.

Nothing calls `enforce` for the connector. Call it as the last statement of `makeWithoutExceptionHandling` in the configuration factory, before the configuration is returned. The CDK builds the configuration for each operation that has one: check, discover and read in a source, check and write in a destination. The rule thus stops each operation, not only check.

What the platform shows depends on the operation. For check, it is the message of the rule. For the other operations, base 1.1.0 reports an error that is thrown while the operation is created with its own text, `Failed to initialize connector operation`, as a configuration error. The error of the rule is the cause of that error: its message is in the stack trace of the error trace message and in the log of the connector. The conformance suite reads the message of the rule from there.

In deployments other than Airbyte Cloud, `enforce` does nothing.

A source:

```kotlin
class MySourceConfigurationFactory(private val featureFlags: Set<FeatureFlag>) :
    SourceConfigurationFactory<MySourceConfigurationSpecification, MySourceConfiguration> {

    override fun makeWithoutExceptionHandling(
        pojo: MySourceConfigurationSpecification,
    ): MySourceConfiguration {
        val sshTunnel: SshTunnelMethodConfiguration? = pojo.tunnelMethod
        CloudHostCheck.validate(pojo.host, sshTunnel.isTunnel(), featureFlags)

        val jdbcProperties: Map<String, String> = buildJdbcProperties(pojo)
        val configuration = MySourceConfiguration(pojo.host, pojo.port, jdbcProperties, sshTunnel)

        CloudConnectionPolicy.enforce(
            ConnectionSecurity(
                // The connector knows its driver: these values of sslmode always encrypt.
                encrypted = jdbcProperties["sslmode"] in setOf("require", "verify-ca", "verify-full"),
                tunnelled = sshTunnel.isTunnel(),
                encryptedModes = listOf("require", "verify-ca", "verify-full"),
            ),
            featureFlags,
        )
        return configuration
    }
}
```

A destination calls the same function at the same place, in its `DestinationConfigurationFactory`. This destination has no SSH tunnel setting, and it starts with a warning:

```kotlin
override fun makeWithoutExceptionHandling(pojo: MySpecification): MyConfiguration {
    CloudHostCheck.validate(pojo.host, tunnelled = false, featureFlags)

    val configuration = MyConfiguration(pojo.host, pojo.port, connectionProperties(pojo))

    CloudConnectionPolicy.enforce(
        ConnectionSecurity(
            encrypted = configuration.connectionProperties["encrypt"] == "true",
            tunnelled = false,
            tunnelAvailable = false,
        ),
        featureFlags,
        CloudConnectionPolicy.Enforcement.WARN,
    )
    return configuration
}
```

#### Start with a warning

`Enforcement.FAIL`, the default, refuses a configuration that does not satisfy the rule. For a connector with saved configurations that the rule would refuse, release the call with `Enforcement.WARN` first. `WARN` logs one warning for each call and continues. The warning starts with `CloudConnectionPolicy.WARNING_PREFIX`, `Cloud connection policy not satisfied:`, so that the occurrences can be counted in the logs. Change to `FAIL` in a later release of the connector, and flag that release as a breaking change.

### Test fixtures

The test fixtures are for the tests of a connector. They create all keys and certificates in the JVM when a test runs. They do not read a file from the repository and they do not use programs of the machine such as `openssl`.

`io.airbyte.cdk.security.certs`:

- `TestCertificateAuthority(name, algorithm)` is a certificate authority. `server(dnsNames, ipAddresses, notBefore, notAfter, algorithm)` and `client(commonName, algorithm)` issue a `TestIdentity`. `intermediate(name)` gives an authority below it. `rootCertificatePem` is the self-signed certificate above an authority; for an authority that is not an intermediate it is `certificatePem`.
- `TestIdentity` has `certificatePem`, `chainPem` (the certificate, then its intermediates, without the root) and `keyPem(format, passphrase)`.
- `KeyAlgorithm` is `RSA_2048`, `EC_P256` or `ED25519`. `KeyFormat` is `PKCS8`, `PKCS1`, `SEC1`, `PKCS8_ENCRYPTED` or `LEGACY_ENCRYPTED`.

`io.airbyte.cdk.security.fixtures`:

- `TlsDatabaseFixture` is a database server in a container. It gives the connection values (`host`, `port`, `database`, `username`, `password`), the CA to trust (`trustedCaPem`, the root certificate also when the fixture was started with an intermediate authority), a client identity (`clientIdentity`) and a query that tells whether a session is encrypted (`sessionEncryptedQuery`). `clientIdentities` lists every client identity that the server accepts: `clientIdentity` and, where the database takes them, identities with keys of other algorithms.
- `present(ServerCertificate)` makes the server present a certificate that is `VALID`, for a `WRONG_HOST`, `EXPIRED`, or from an `OTHER_CA`. `tls(ServerTls)` sets the server to `OFF`, `OFFERED` or `REQUIRED`. `requireClientCertificate(true)` makes the server ask for a client certificate.
- The `VALID` certificate has names for `localhost`, `127.0.0.1`, `::1`, the host of the fixture, and the IPv4 addresses of the machine that are not loopback addresses. A test of the Airbyte Cloud deployment, where a connector refuses a loopback host, connects to one of those addresses. Each address is an `iPAddress` name. Each IPv4 address is also a `dNSName` with the address as its text, because some drivers compare the host of a connection with the common name and the DNS names only. `EXPIRED` and `OTHER_CA` have the same names.
- `runSql(sql)` runs statements in the database with the client program in the container, to create tables and rows or to enable change data capture. The statements do not go through the TLS settings of the test.
- `PostgresTlsFixture.start()` and `SqlServerTlsFixture.start()` are the two implementations.
  - The PostgreSQL server changes a setting with a configuration reload. A change returns when the server applies it; when the server log says that the server did not apply a file, the change fails with an `IllegalStateException` and the server and the fixture keep their earlier setting. The fixture has client identities with an EC P-256, an RSA 2048 and an Ed25519 key.
  - The SQL Server restarts for each change, which takes some seconds; it has no `ServerTls.OFF` and no client certificates. Its container is bound to a host port that the fixture chooses, so that the port stays the same after a restart. When another process takes that port before the container is bound to it, the fixture starts again on another port.

The fixtures have no driver. The test connects with the driver of the connector:

```kotlin
PostgresTlsFixture.start().use { server ->
    server.runSql("CREATE TABLE users (id INT PRIMARY KEY, name TEXT)")
    server.tls(ServerTls.REQUIRED)
    server.present(ServerCertificate.WRONG_HOST)

    val config = myConnectorConfig(
        host = server.host,
        port = server.port,
        database = server.database,
        username = server.username,
        password = server.password,
        sslMode = "verify-full",
        caCertificate = server.trustedCaPem,
    )
    // A check with this configuration must fail: the certificate is for another host name.
}
```

The fixtures need Docker. The SQL Server image is an amd64 image of about 2.2 GB, and its server needs about 2 GB of memory.

### Conformance suite

The conformance suite is one set of test cases for the encryption modes of a database. The source and the destination of the database both run it, each against a server that the suite reconfigures. It shows that each mode of a connector does what the mode promises, and it writes a result file for each connector. The two files of a pair show whether the pair has parity.

A connector writes one test class and one harness:

```kotlin
class MySourceTlsConformanceTest :
    TlsConformanceTest(PostgresTlsContract, MySourceTlsHarness())

class MySourceTlsHarness : TlsConformanceHarness {
    override val side = Side.SOURCE
    override val operations = listOf("check", "discover", "read")
    override val hasCdc = true
    override val downgradeParameter = "sslmode" to "disable"
    override val knownGaps = emptySet<KnownGap>()

    override fun startDatabase(authority: TestCertificateAuthority): TlsDatabaseFixture =
        PostgresTlsFixture.start(authority).also {
            it.runSql("CREATE TABLE users (id INT PRIMARY KEY, name TEXT)")
        }

    // The configuration JSON of the connector, with its own keys.
    override fun config(mode: String, fixture: TlsDatabaseFixture, inputs: TlsInputs): String =
        myConfigJson(mode, fixture, inputs)

    // The operation, through the command line entry point of the connector.
    override fun run(operation: String, config: String, cloud: Boolean): OperationResult =
        ConnectorOperations.source(operation, config, cloud, myCatalog.takeIf { operation == "read" })

    // A statement, through the code with which the connector opens its connections.
    override fun query(config: String, sql: String, cloud: Boolean): String =
        myConnectionFactory(config, cloud).use { it.queryFirstValue(sql) }

    // The same statement on a connection with the properties of change data capture, alone.
    override fun queryCdc(config: String, sql: String, cloud: Boolean): String =
        myCdcConnectionFactory(config, cloud).use { it.queryFirstValue(sql) }

    override fun secretsIn(config: String): List<String> = listOf(myPassword(config))
}
```

- **The contract.** A `TlsContract` lists the modes of a database, and a `TlsModeContract` says what one mode does: whether it always encrypts (`encrypts`), whether it encrypts with a server that offers TLS or that requires TLS (`encryptsWhenOffered`, `encryptsWhenRequired`), whether it verifies the chain and the host name, and whether it takes a CA certificate and a client certificate. The values are what the driver of the database documents. `PostgresTlsContract` and `SqlServerTlsContract` are in the toolkit. The source and the destination pass the same object. A database with one connector has its contract, and its `TlsDatabaseFixture`, in the connector.
- **The harness.** A `TlsConformanceHarness` is what the suite calls. `config` builds the configuration from a mode, the fixture and a `TlsInputs` (certificates, an SSH tunnel marker, user parameters, change data capture). `run` runs one operation, with the feature flag of Airbyte Cloud when `cloud` is `true`, and returns an `OperationResult`: success or not, the message of the configuration error that the connector raised, and everything the operation wrote. `query` returns the first value of a statement. `operations`, `hasCdc` and `downgradeParameter` say which cases the connector has.
  - `queryCdc` is optional. It runs a statement on a connection that the connector opens the way its change data capture does, and through no other connection. A harness that does not have it gets the `cdc` case as `skipped`, with the reason.
  - `watchedDirectories` is optional. It names directories, next to the working directory, in which no call may leave a new file, for example a directory of its own to which the connector writes temporary files. Name only a directory that nothing else writes to while the suite runs; the temporary directory of the machine is not such a directory.
- **`ConnectorOperations`** runs an operation of a connector on the CDK in the JVM of the test, through `CliRunner` of the base test fixtures: `ConnectorOperations.source(operation, config, cloud, catalog, state)` and `ConnectorOperations.destination(operation, config, cloud, catalog, messages)`. The output of the result is each message as a JSON line and then the log lines, which `ConnectorLogs` collects. The configuration error message of the result is the message of the `ConfigErrorException` that the connector threw: the innermost one in the chain of causes of the error that the operation reported, which `ConnectorOperations` reads from the stack trace of the error trace message. It is therefore the message of the connector also for an operation other than check, where the CDK reports `Failed to initialize connector operation`. A check that fails without a `ConfigErrorException`, for example because the server refuses the connection, has no configuration error message, although the CDK reports every failure of check with the failure type `config_error`. A harness is free to run the connector another way.
- **Known gaps.** `knownGaps` lists the cases that a connector does not pass yet: `KnownGap(caseId, reason, trackingUrl, finding)`. `finding` is a part of the text of the finding that the gap covers, as the suite prints it for the failing case, for example `a certificate for another host name`. A listed case that fails with that finding only is reported as a gap and does not fail the build. When the case also fails with a finding that does not contain the text, the case fails: a gap covers one finding, not the case. A listed case that passes fails the build, and so does a gap that names no case. The list can thus only become shorter.

The suite generates these cases for each mode. The id of a case is `<mode>/<case>`, and each case is one JUnit dynamic test with that name.

| Case | What it checks |
| --- | --- |
| `connects` | With a server that offers TLS and has a valid certificate, `check` succeeds, and the server reports the session as encrypted exactly when the contract says so |
| `tls-required` | A mode that always encrypts fails with a server without TLS. Another mode, with a server that refuses plain connections, fails or gets an encrypted session, as the contract says |
| `verify-chain`, `verify-expired` | A mode that verifies the chain refuses a certificate of an unknown authority and an expired certificate. Another mode connects |
| `verify-host` | A mode that verifies the host name refuses a certificate for another name. Another mode connects |
| `client-certificate` | For a mode that takes one: a server that requires a client certificate accepts each client identity of the fixture (`clientIdentities`), with its key in each PEM form that exists for the algorithm of the key, with and without a passphrase, and refuses a configuration without a client certificate. With `PostgresTlsFixture` these are an EC P-256, an RSA 2048 and an Ed25519 key: each as PKCS#8 and as encrypted PKCS#8, the RSA key also as PKCS#1, the EC key also as SEC1, and these two also encrypted with a `DEK-Info` line |
| `cloud-rule/<operation>` | For each operation: on Airbyte Cloud, a mode that does not always encrypt ends with a configuration error that starts with `CloudConnectionPolicy.MESSAGE` or `MESSAGE_NO_TUNNEL`, and not when the configuration has an SSH tunnel. A mode that always encrypts succeeds. In other deployments no operation ends with that message |
| `cloud-downgrade` | For a mode that always encrypts and a connector with a `downgradeParameter`: on Airbyte Cloud, `check` with that user parameter ends in one of three ways. It ends with the configuration error of the Cloud rule; or with another configuration error of the connector, for example because the connector does not take the parameter; or it succeeds and the server reports the session as encrypted. A `check` that fails with an error that is not a configuration error fails the case, and so does a session that is not encrypted |
| `files` | After each call for the mode, the suite looks at three places. The working directory of the test: no new file below it. The directories that `watchedDirectories` names: no new file below them. The files of `PrivateMaterialFiles.process`: each has mode 0600 in a directory of mode 0700, and none exists after `close()`. The suite does not see a file that the connector writes to another place, for example with its own code to the temporary directory of the machine |
| `secrets` | Nothing that a call for the mode printed contains a value of `secretsIn`, a line of the client key, its passphrase, or a password that the toolkit generated. What a call printed is the output of its `OperationResult` and what the JVM wrote to `System.out` and `System.err` during the call. The suite looks for a value of `secretsIn` and for the passphrase as they are and in the form that they have inside a JSON string, and for each line of 16 characters or more of a value with line breaks |
| `cdc` | For a mode that verifies the chain and a connector with `hasCdc`. With a server that refuses plain connections: `read` with change data capture succeeds, and the connection of change data capture alone (`queryCdc`) gets an encrypted session. When that server has a certificate of an unknown authority: the `read` fails, and the connection of change data capture alone fails too. A `read` opens the main connection of the source first, so only the second check of each pair shows what the connection of change data capture does. Without `queryCdc` the case is skipped |

How the suite runs:

- The first dynamic test, `suite/run`, starts the database, runs all cases and stops the database. The steps of the cases run in groups, one group for each server setting, in an order in which one setting changes at a time. A SQL Server, which restarts for each change, thus restarts five times.
- A case that needs a setting that the server does not have is skipped, with the reason of the fixture. With SQL Server these are the cases that need a server without TLS.
- A connector on Airbyte Cloud refuses a loopback host. The Cloud cases (`cloud-rule/<operation>` and `cloud-downgrade`) therefore connect to an address of the machine that is not a loopback address and that reaches the port of the fixture. On a machine without such an address these cases are skipped. Where the environment variable `CI` is `true` they fail instead, so that a build in CI cannot pass without them.
- After each call of the harness the suite closes `PrivateMaterialFiles.process`, as the end of the process of a connector does. `run`, `query` and `queryCdc` must build the configuration again on each call.
- During each call of the harness the suite collects what the JVM writes to `System.out` and `System.err`, and puts the earlier streams back when the call ends. A harness that runs the connector in another process returns what that process wrote in the output of its `OperationResult`.
- The suite looks for new files in the working directory of the test, without the directory `build` and the directories whose names start with a dot, and in the directories that `watchedDirectories` names.
- `PrivateMaterialFiles.process` and the standard streams belong to the whole JVM. `TlsConformanceTest` therefore has the JUnit annotation `@Isolated`, which a subclass inherits: no other test class runs in the same JVM while the suite runs. A test class of the connector that closes or inspects `PrivateMaterialFiles.process` itself needs `@Isolated` too.

Run the suite with the tests of the connector, for example `./gradlew :airbyte-integrations:connectors:source-example:test --tests '*TlsConformanceTest'`. It needs Docker.

The run prints the mode × case table and writes the result to `build/tls-conformance/<database>-<side>.json` in the directory of the connector, for example `build/tls-conformance/postgres-source.json`:

```text
TLS conformance: postgres source
case                 disable  allow  prefer  require  verify-ca  verify-full
connects             pass     pass   pass    pass     pass       pass
tls-required         pass     pass   pass    pass     pass       pass
client-certificate   -        -      -       -        pass       pass
```

An outcome is `pass`, `gap`, `skipped`, `fail` or `stale-gap`; `-` means that the mode does not have the case. The file also has the modes of the contract with what each one promises, the known gaps, and one line of detail for each case that did not pass. A run deletes the file of an earlier run when it starts, so a run that ends early leaves no result.

`TlsParityMatrix.of(sourceFile, destinationFile)` merges the files of the two connectors of a database, and `render()` gives the table of the pair with its verdict. An outcome `skipped` means that the case was not verified; it never counts as a case that passed. Parity is reached when all of this holds:

1. Each file has at least one case, and at least one of its cases passed. A file without cases, or with skipped cases only, verifies nothing.
2. Neither connector has a known gap.
3. Both files have the same modes, with the same promises for each mode.
4. A case that both connectors have ended the same way on both sides: it passed on both, or it was skipped on both. A case that passed on one side and was skipped on the other is a difference, and so is each `fail`, `gap` and `stale-gap`.
5. A case that only one connector has is one that depends on the side, such as `cloud-rule/discover`, `cloud-downgrade` or `cdc`, and it passed or was skipped.

`notVerified` lists the cases that were skipped under rule 4 or 5. Parity is then reached for the cases that ran, and `render()` prints the list after `Parity reached.`

```kotlin
val matrix = TlsParityMatrix.of(
    Path.of("airbyte-integrations/connectors/source-example/build/tls-conformance/example-source.json"),
    Path.of("airbyte-integrations/connectors/destination-example/build/tls-conformance/example-destination.json"),
)
// Ends with "Parity reached.", with "Parity reached. Not verified, because skipped:" and a
// list, or with "Parity not reached:" and the list of differences.
println(matrix.render())
```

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

The workflow [`java-bulk-cdk-security-tests.yml`](../../../../.github/workflows/java-bulk-cdk-security-tests.yml) runs on each pull request that changes the toolkit, `core/base` or the build logic (`buildSrc`, the root build files, the build files of the Bulk CDK). It has two jobs, one for the build against the pinned base and one for this command; each job runs every test of the toolkit. Publish tasks fail when this property is set.

## Build and test

```bash
# Compile, run the tests and SpotBugs, and check the published metadata.
./gradlew :airbyte-cdk:bulk:securityCdkBuild

# The same with warnings as errors, as in CI.
CI=true ./gradlew :airbyte-cdk:bulk:securityCdkBuild --rerun-tasks

# Without the tests that start a database container.
./gradlew :airbyte-cdk:bulk:securityCdkBuild -DskipSlowTests=true
```

The tests of the two database fixtures and the tests that run the conformance suite with a real driver start containers. They have the JUnit tag `slow`. `-DskipSlowTests=true`, the switch of the connector builds, leaves them out; the other tests run in some seconds and need no Docker. The workflows do not set the switch, so CI runs all tests. The test classes run in several JVMs, and the tests let only one SQL Server container run at a time (`SqlServerSlot`).

With `CI=true` the Cloud cases of the conformance suite must run, so the machine needs an address that is not a loopback address and that reaches the ports that Docker publishes.

Each test class that closes or inspects `PrivateMaterialFiles.process`, or that runs the conformance suite, has the JUnit annotation `@Isolated`: `PrivateMaterialFilesTest`, `TlsConformanceSuiteTest`, `TlsConformanceJUnitTest`, the two mutation tests, and the self-tests through `TlsConformanceTest`. No other test class runs in the same JVM at the same time.

The conformance suite is tested in two ways. `TlsConformanceSuiteTest` and `TlsConformanceJUnitTest` run it against a connector in miniature and a database that exists in memory only. The tests with the tag `slow` run the same connector with the PostgreSQL JDBC driver and the Microsoft JDBC driver against the two fixtures: `PostgresSourceConformanceSelfTest`, `PostgresDestinationConformanceSelfTest` and `SqlServerConformanceSelfTest` pass every case, and `PostgresConformanceMutationTest` and `SqlServerConformanceMutationTest` break one promise of the connector at a time and assert which cases fail. The two drivers are `testImplementation` dependencies.

The build of the toolkit compiles `core/base` and the toolkit only. A test that compares the toolkit with code of another module uses recorded outcomes: `CloudHostCheckRecordedOutcomesTest` reads the outcomes that the host check of the `extract-jdbc` toolkit gave for the same hosts. Record them again when that host check changes; the comment at the start of the test resource says from which file they come.

### Record the host check outcomes again

The resource `src/test/resources/io/airbyte/cdk/security/host/cloud-host-check-recorded-outcomes.tsv` is written by a recorder that is not in the repository. To record it again:

1. Add this line to `build.gradle` for the time of the recording:

   ```groovy
   testImplementation(project(':airbyte-cdk:bulk:toolkits:bulk-cdk-toolkit-extract-jdbc')) { transitive = false }
   ```

2. Add a JUnit test in `src/test/kotlin/io/airbyte/cdk/security/host` that calls `io.airbyte.cdk.check.CloudHostCheck` for each host of the table and each call that the `calls` line of the resource names: `validate(host, sshTunnelMethod, featureFlags)` and `validateHostSyntax(host, featureFlags, message)`. The test writes one `calls` line, one `outcome` line for each different pair of exception class and message, and one `host` line for each host.
   - SSH tunnel methods: `null`, `SshNoTunnelMethod`, `SshKeyAuthTunnelMethod("bastion.example.com", 22, "airbyte", "not a key")` and `SshPasswordAuthTunnelMethod("bastion.example.com", 22, "airbyte", "not a password")`.
   - Deployments: `setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)` and `emptySet()`.
   - The message for `validateHostSyntax`: `"Enter only the host domain in Host."`, and the call without a message.
3. Run the test. Put the comment header of the resource in front of its output, with the new commit and the new `git hash-object` value of `CloudHostCheck.kt`.
4. Delete the test and remove the line from `build.gradle`.

The outcomes in the repository were recorded at commit `e5795820c09`, blob `3df0868a50018caf74e1f679d8e87be50a40f060`.

To see what a release declares to its consumers, publish to a directory and read the files there:

```bash
./gradlew :airbyte-cdk:bulk:toolkits:bulk-cdk-toolkit-security:publishCdkPublicationToMavenLocal -Dmaven.repo.local=/tmp/security-toolkit-repository
```

## Release

1. Change the code.
2. Increase the version in `version.properties`. Before 1.0.0, increase the minor version for a change that breaks the API and the patch version for all other changes.
3. Add an entry at the top of `changelog.md`. The `Changelog Update Check` workflow fails a pull request that changes `version.properties` without `changelog.md`.
4. Merge the pull request. The workflow [`java-bulk-cdk-security-publish.yml`](../../../../.github/workflows/java-bulk-cdk-security-publish.yml) runs on each push to `master` that changes a file in this directory. It runs `checkSecurityVersion`, `securityCdkBuild` and `securityCdkPublish`.

`checkSecurityVersion` fails if the version is already in the Maven repository. A merged change to this directory that does not increase the version therefore fails the publish workflow and publishes nothing.

A release of the toolkit does not release the base, the extract core or the load core, and a release of one of those does not release the toolkit.
