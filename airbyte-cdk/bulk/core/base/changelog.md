## Version 1.2.0

[#94514](https://github.com/airbytehq/airbyte/pull/94514) — The SSH tunnel client can verify the identity of the bastion and read passphrase-protected private keys. `createTunnelSession` and `startTunnelAndGetEndpoint` keep their signatures. Every new input is pasted content: no key, certificate, `known_hosts` file or SSH configuration is read from the file system of the connector.

- Trusted host keys: public key lines, or `ssh-keyscan` output as it is (`known_hosts` lines, hashed host fields included). The host field is ignored: every key listed is trusted for this bastion, whatever host name its line carries; a line whose host field has a negated pattern (`!host`) is refused. The bastion must present one of these keys. The client's host key algorithm preference is reordered so that a bastion with several host keys presents one of a trusted type, and with trusted host keys only the client does not offer the certificate algorithms.
- Trusted host CA keys: public key lines, with or without a `@cert-authority` marker. The bastion must present a host certificate that is signed by one of these keys with `ssh-ed25519`, `ecdsa-sha2-nistp256/384/521`, `rsa-sha2-256` or `rsa-sha2-512`, is of the host type, is valid now, names the configured tunnel host among its principals (`*` and `?` patterns as in OpenSSH) and has no critical options. With both settings, a certificate that is not acceptable counts as its plain key, as in OpenSSH.
- A line that is not understood in either setting is a config error that names the setting and the line number. So is content that has comment lines but no key.
- With neither setting, every plain host key and every host certificate that is valid in itself is accepted as before, and one warning per tunnel logs the type and `SHA256:` fingerprint of the presented key.
- Host certificates are checked by the CDK (`SshHostKeyVerifier`) in every mode, and by nothing else: the SSH library's own certificate check is not used (`certificateBlindKeyExchanges`, which keeps the library's key exchanges by name and order). A certificate must be of the host type, valid now, signed by a CA key with an algorithm that fits the key and a signature that verifies, name the tunnel host among its principals (as typed, or for an IP address in its canonical form) and have no critical options. Principals are matched with `*` and `?` in linear time.
- A key of the `tunnel_method` object that is no setting of the variant and whose name, without regard to case and `_`, starts with `trusted` or contains `passphrase` (`trusted_host_key`, `trustedHostKeys`, `sshKeyPassphrase`) is a config error that names the key and the setting it may stand for. Other unknown keys are ignored as before, and so are the settings of the other SSH variant.
- Private keys protected by a passphrase are read in the OpenSSH, legacy PEM and PKCS#8 formats. `org.bouncycastle:bcpkix-jdk18on` 1.86 is a new runtime dependency, needed for PKCS#8.
- The SSH tunnel variants have three new optional settings that carry these inputs: `ssh_key_passphrase` (`SshKeyAuthTunnelMethod.sshKeyPassphrase`), and `trusted_host_keys` / `trusted_host_ca_keys` (`trustedHostKeys` / `trustedHostCaKeys`, declared on the new sealed interface `SshBastionTunnelMethod`, which both SSH variants implement and which also declares `host`, `port` and `user`). `MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification` binds them. A configuration without these keys parses as before.
- `SshTunnelSpecification` (new) adds the `tunnel_method` setting to a connector specification through class delegation: `class MySpecification : ConfigurationSpecification(), SshTunnelSpecification by SshTunnelSpecificationState()`. The CDK owns the JSON key, title, description, variants and the binding of `airbyte.connector.config.tunnel_method.*`; the connector keeps an optional override of `getTunnelMethodValue()` for the `order` and `group`, and reads the value from `sshTunnelMethod()`. A specification that declares the `tunnel_method` members itself continues to work unchanged.
- `SshBastionContainer` (test fixtures) gains `hostPublicKeys`, `hostCaPublicKey` and a constructor with `hostCertificate`, which makes the bastion present host certificates signed by a test certificate authority.

`SshTunnelManager` (new) is the one owner of the SSH tunnel of a configuration, for sources and destinations. `SshTunnelManager.of(host, port, tunnelMethod).endpoint()` returns the `SshTunnelEndpoint` (`host`, `port`) to connect to, with or without a tunnel; a source can pass its configuration instead, `SshTunnelManager.of(sourceConfiguration)`. This is the recommended way for a connector to get the endpoint.

- `of` returns the same manager for equal arguments (database host without surrounding white space, port, tunnel method, connection options) anywhere in the process, with or without dependency injection. Everything that asks for one tunnel shares one SSH session. Nothing is opened before the first `endpoint()` call.
- The first `endpoint()` call opens the tunnel in one attempt (at most 15 seconds to connect and 15 for the key exchange and the login, after the name of the bastion is resolved). A failure is thrown to the caller, stops the SSH client that was started and takes the manager out of the registry; the next call tries again. A refused host key or a refused login is remembered for 30 seconds, during which the same config error is thrown without contacting the bastion. A jump server that cannot be reached is a `TransientErrorException` that names it, see the behavior changes, and is not remembered: the next call dials again.
- The local endpoint of a tunnel does not change. When the SSH client learns that the session is lost, the manager re-connects in the background on the same local port: at once, then after pauses of 1, 2, 4, 8 and 16 seconds, then every 16 seconds until the tunnel is back or the manager is closed. A session that is lost within 30 seconds of being established counts as short-lived: from the second short-lived session in a row the first attempt waits as well, for 1, 2, 4, 8 and then 16 seconds, so a bastion that takes the login and then ends the session is not dialled in a tight loop. One call of `endpoint()` is therefore enough to learn the address. While the tunnel is down nothing listens on the local port, and a connection that is opened then is refused.
- A re-established tunnel carries new connections only. Every connection that was open through the tunnel when the SSH session was lost has ended and is not carried over. What goes on after a loss is everything that opens a new connection: a connection pool replaces the connections that ended, and a connector that was between two queries opens a connection for the next one. What fails is a statement that is running, or a replication stream that is being read, when the session is lost: the driver reports that its connection ended (a reset, an end of stream, an I/O error), and the query or the change data capture read fails with that error. The change data capture engines do not connect again, by design, so the sync fails and the next sync resumes from the saved state.
- The client learns of a loss when the connection is closed or reset, and, new in this version, when the bastion does not answer the keep-alive requests for about 30 seconds: the global keep-alive request is sent with "want reply" (`HEARTBEAT_NO_REPLY_MAX`, 15 requests at the default interval of 2 seconds, never fewer than 3). Any reply counts, also the "request failed" of a server that does not know the request. A loss that the network does not report is not noticed when the global heartbeat interval is zero.
- A reconnect verifies the identity of the bastion again, with the same trust settings, and uses the keys that were parsed for the first connection. An unreachable bastion, a timeout, a refused login (repeated every 16 seconds only) and a local port that something else holds (`BindException`; the tunnel never moves to another port) are repeated, and are transient to a caller of `endpoint()`: a refused login or a timeout on a reconnect is a `TransientErrorException`, where on the first connection each is a config error. A bastion whose host key or certificate is not trusted, or that cannot prove that it holds the key it presents, ends the background reconnect.
- What went wrong with a lost tunnel is visible to a caller of `endpoint()` and in the log, not to a driver that connects to the local port, which sees a refused connection. `endpoint()` waits for a lost tunnel for at most 60 seconds, interruptibly, and then throws a `TransientErrorException` with the latest reason while the reconnect goes on; for a bastion that is not trusted it throws the config error, and tries once more per call after 30 seconds. A connector that wants to report the reason calls `endpoint()` where it handles a failed database connection.
- The first attempt to re-establish a lost tunnel is made before anything about the loss is logged. A connector logs to its standard output, and a log call does not return while nobody reads that output; until the tunnel is back nothing listens on its local port. The lines about the loss, about what the attempt did and about its outcome are written when the attempt is over, in that order, and the lock of the manager is not held while they are written, so a caller of `endpoint()` does not wait for them. Later attempts log as they go. The warnings that the SSH library logs on its own threads are not held back; they are written without making those threads wait, see the behavior changes.
- `close()` ends the SSH session, stops the SSH client, frees the port and ends the background reconnect, for which it waits for at most 5 seconds; calling it twice, or while another thread waits in `endpoint()`, is safe, and a connection that is established while `close()` runs is closed as well. Connectors do not call it: the connector runner closes every manager before it ends the process, and a JVM shutdown hook does the same for a process that exits in another way (not for one that is killed). Both give each manager its own thread and 10 seconds in total, and from then on `of` and `endpoint()` throw `IllegalStateException` instead of opening a tunnel. A connector that runs inside a test JVM does not exit: `SshTunnelManager.closeAll()` or `close()` closes its tunnels, and a tunnel that is left open is re-established for as long as the JVM runs.
- Without a tunnel (`SshNoTunnelMethod` or null) the manager returns the database host and port and owns nothing, so a connector needs no special case.
- `SshTunnelEndpoint.toString()` is `host:port`, with an IPv6 address in brackets.
- `SshConnectionOptions.DEFAULT` (new) names the keep-alive settings that apply when a connector passes none, and that a configuration without the additional parameters gets: a session heartbeat every second, a global keep-alive request every 2 seconds, no idle timeout. `SshTunnelManager.of(host, port, tunnelMethod)` uses it.
- `SshConnectionOptions.fromAdditionalProperties` takes the keep-alive keys of a configuration (`session_heartbeat_interval`, `global_heartbeat_interval`, `idle_timeout`, at the top level, in milliseconds, 0 for off) as any JSON number: a whole number from 0 to 31536000000 (365 days), also written as `5000.0` or `5e3`. Any other value (text in quotes included, a negative number, a fraction, a larger number) is ignored: the key keeps its default, and one warning per key names the key and the kind of value, never the value, and says that a later version will refuse it. A value from 1 to 99 is used, with a warning that the unit is milliseconds. The key names and the limits are constants of `SshConnectionOptions`. A configuration whose settings differ from the default logs the three settings at info level.
- `createTunnelSession` and `startTunnelAndGetEndpoint` remain, with their signatures, for the connectors that call them, and now go through the manager: `startTunnelAndGetEndpoint(ssh, host, port)` is `SshTunnelManager.of(host, port, ssh).endpoint().toString()`, and `createTunnelSession(remote, ssh, options)` returns a `TunnelSession` whose `address` is the manager's endpoint. They are not annotated `@Deprecated` in this version, because connector builds fail on Kotlin warnings in CI; their documentation points to `SshTunnelManager`.

#### What a CDK consumer must know

- Every error that the SSH tunnel code throws on purpose is an `SshTunnelError`: an `SshTunnelConfigErrorException`, which extends `ConfigErrorException`, or an `SshTunnelTransientErrorException`, which extends `TransientErrorException`. Messages and causes are what they were, and code that catches the two base types catches these as before. A tunnel error is recognised by this type, never by its message. The beginning of the message for a jump server that cannot be reached is also the constant `SSH_JUMP_SERVER_UNREACHABLE_MESSAGE_PREFIX`, for a test that compares text.
- `SshTunnelExceptionClassifier` (new) is a bean of every connector, source or destination, and is asked before every other exception classifier: its order is `SSH_TUNNEL_CLASSIFIER_ORDER`, `Int.MIN_VALUE`, which is reserved for it and is not a setting. It reports the outermost `SshTunnelError` among an exception and its causes as a config error or a transient error with the message of that error, and has no answer for an exception without one. A connector needs no classifier rule for a failure of the tunnel, and a rule can neither reclassify nor reword one: a rule for the messages of the tunnel, or for the text of the SSH library's exception, is never asked about a tunnel error and can be deleted. A connector that must classify tunnel errors itself replaces the bean, with `@Replaces(SshTunnelExceptionClassifier::class)` on a classifier of its own.
- `ConfigErrorException` and `TransientErrorException` are `open`, for these two subclasses. A connector throws the base types as before.
- A connector that calls `createTunnelSession` or `startTunnelAndGetEndpoint` compiles unchanged and gets the shared SSH session, the reconnect and the close at exit. To adopt the manager, replace the call and the `when` over the tunnel method around it with `SshTunnelManager.of(host, port, tunnelMethod).endpoint()`, and read `host` and `port` from the result (`toString()` is `host:port`).
- The reconnect brings the tunnel back for new connections. It does not keep a running query or a running change data capture read alive: the connection under it ended with the SSH session. A connector classifies the driver error of such a connection as transient (a `TransientErrorException`, or a transient rule of its exception classifier), because trying the sync again is what resolves it.
- `TunnelSession` is now a snapshot of the endpoint. `TunnelSession.close()` closes nothing: the tunnel belongs to its manager, which other callers of an equal configuration share. A test that relied on `close()` closes the manager, `SshTunnelManager.of(...).close()`.
- `toString()` of `SshKeyAuthTunnelMethod` and `SshPasswordAuthTunnelMethod` prints host, port and user, and `set` or `unset` for the other settings.
- `ValidatedJsonUtils.parseUnvalidated` throws the `ConfigErrorException` that a setting raised while the configuration was read, with its message, instead of wrapping it in "failed to map valid json".
- Every connector whose specification has `tunnel_method` gets the three settings in its generated spec on upgrade, so its expected-spec fixtures change.
- `SshKeyAuthTunnelMethod` and `SshPasswordAuthTunnelMethod` have new trailing constructor parameters with default `null`. `@JvmOverloads` keeps the previous constructors, so existing positional calls compile and link, but `copy(...)` and `componentN` have new signatures and need a recompile. `when` over `SshTunnelMethodConfiguration` stays exhaustive.

#### Behavior changes

- SSH tunnels are closed when the connector process exits through the connector runner or a JVM shutdown. Before, the SSH client and its session were never closed.
- A tunnel whose SSH session is lost is re-established on the same local port, as described above, and a connection that is opened after that works. Before, the local port stayed closed for the rest of the run, so every later connection failed. Database connections that were open through the tunnel are lost either way: a query or a change data capture read that is running when the session is lost fails, as it did before.
- The keep-alive request asks for a reply, and a session without replies for about 30 seconds is closed and re-established. Before, such a session stayed open until the operating system gave up on the connection.
- The keep-alive keys of a source configuration (`session_heartbeat_interval`, `global_heartbeat_interval`, `idle_timeout`) are honoured for every JSON number. Before, a value up to 2147483647 was ignored and the default applied, so a configuration that carries these keys changes its keep-alive timing on upgrade. A value that is not a whole number of milliseconds from 0 to 31536000000 is still ignored, now with a warning, and will be refused in a later version; no configuration fails because of these keys in this version. Before, a number below -2147483648 or above 31536000000 was passed to the SSH client; it gets the default and the warning as well.
- Calls of `createTunnelSession` or `startTunnelAndGetEndpoint` with equal arguments share one tunnel and one SSH session. Before, each call opened its own. A connector that called them once for the host and once for the port now opens one SSH session instead of two. `TunnelSession.close()` from these calls no longer closes anything.
- `createTunnelSession(remote, null, options)` returns the address of `remote`, as for `SshNoTunnelMethod`. Before, it threw `NotImplementedError`.
- A tunnel that fails to open stops its SSH client. Before, the started client kept running.
- A password that the `keyboard-interactive` method sent in answer to a password prompt is not sent again by the `password` method of the same connection. Before, a password that was refused for `keyboard-interactive` was sent again for `password`. A bastion whose `keyboard-interactive` method asks for something else gets the password through the `password` method, as before.
- With no trusted host key configured, the warning that the bastion is not verified is logged once per tunnel, not once per SSH session, so a reconnect does not repeat it. A bastion that presents a different host key later is reported once more, with both fingerprints.
- With trusted host keys only, the client no longer offers the host certificate algorithms, so a bastion that has a host certificate presents its plain key. Before, they were offered last.
- A host certificate that is not valid in itself is refused by the CDK verifier with the same messages as before ("The SSH bastion presented a host certificate that was refused: ..."), in every mode; the failure underneath is the library's "Server key did not validate" (code 9) where it was a failed key exchange (code 3), and the library no longer logs the key ID and the principals of such a certificate. In a principal only `*` and `?` are wildcards, and every other character stands for itself.
- With a trust setting, a bastion that presents a trusted key or certificate and cannot prove that it holds the key is a config error. Before, it was a `RuntimeException` around the library's "KeyExchange signature verification failed".
- The "The SSH bastion is not trusted" message ends with one more sentence: an unexpected host key can mean that the connection is intercepted, and the new key should be confirmed with the administrator of the bastion before it is trusted.
- A misspelled `trusted...` or `...passphrase...` key in `tunnel_method`, and a Trusted Host Keys or Trusted Host CA Keys line with a negated host field, are config errors. Before, the first was ignored, which left the bastion unverified, and the second was trusted.
- The description of the Trusted Host Keys setting (`trusted_host_keys`) has one more sentence: every key listed is trusted for this jump server, whatever host name its line carries.
- The tunnel no longer offers the SSH identities of the home directory (`~/.ssh/id_*`) to the bastion and no longer applies `~/.ssh/config`. It authenticates with the configured private key or password only, and dials the configured host, in lower case as OpenSSH does.
- These failures are now config errors (`ConfigErrorException`) with a message that says what to change, where they were a `RuntimeException` around an `SshException`, or a raw `FailedLoginException`, `CredentialException` or `IOException`: a bastion that refuses the login (wrong user, key or password, or an authentication method the bastion does not allow); a host key or host certificate that is not trusted, with the types and fingerprints of the presented and the expected keys; a host certificate that is not valid in itself, with or without trust settings, with the reason in fixed wording (text that the certificate carries is not repeated); a private key that cannot be read, that needs a passphrase, or whose passphrase is wrong. Timeouts are config errors as before.
- A jump server that cannot be reached when a tunnel is opened is a transient error (`TransientErrorException`) with one message that names it: "Airbyte could not connect to the SSH jump server at `host:port`. The jump server may be down or unreachable at the moment. Check that it is running, that the SSH Tunnel Jump Server Host and SSH Connection Port are correct, and that its firewall or security group allows Airbyte's IP addresses." Before, it was an unclassified error, a `RuntimeException` around the SSH library's `SshException`, with the library's text. This covers a refused connection, a host name that does not resolve, a host or network that is unreachable, and a connection that is reset or closed before the login is over: a `SocketException` among the causes that is not a `BindException` (`ConnectException` and `NoRouteToHostException` are such), an `UnresolvedAddressException` or `UnknownHostException`, an `IOException` whose message begins with "Connection reset" or "Broken pipe", and the library's "Session is being closed" or "Session is closed" without a disconnect code. The library's exception stays the cause. The error is not remembered: the next `endpoint()` call dials again, and a background reconnect repeats it as before. Unchanged: a timeout is a config error; a disconnect message of the bastion with another code, a key exchange that fails for another reason and a peer that does not speak SSH are a `RuntimeException` around the `SshException`.
- The errors of the SSH tunnel are classified by the CDK, ahead of the classifiers of the connector, and are reported with their own type and message. Before, a connector whose regex classifier is ordered ahead of the default classifier (`exception-classifiers.regex.order` below 1) had its rules tried first, on the messages of the causes as well: a rule for `Connection refused` reported a jump server that refused the connection, or a lost tunnel whose latest attempt was refused, as a failure of the database, and a rule for `timed out after N msec` reported the timeout of the tunnel as a timeout of the database. And a tunnel error that was thrown while the operation of a connector was being set up was reported as the config error "Failed to initialize connector operation": the default classifier takes the outermost typed error, which there is the wrapper of the connector runner. A connection check reports a config error with "Could not connect with provided configuration. Error: " before the message, as before. An exception without a tunnel error among its causes is classified as before.
- The log lines of the SSH library (loggers `org.apache.sshd` and `org.apache.mina`) are written by a thread of the log appender, not by the thread that logs: `log4j2.xml` sends these two loggers through an `Async` appender (`SshLibraryNonBlockingAppender`, not blocking, 4096 lines) to the console appender. Before, the thread that logged wrote the line itself and waited for as long as the standard output of the connector was not read; the SSH library logs on the threads that close a failed session, so the session stayed open or its local port stayed bound, and the tunnel was not re-established until the output was read again. Level, layout and text of these lines are unchanged, with the thread, class, method and line of the caller; next to the lines of other loggers they can come slightly later. While the output is not read, up to 4096 lines of the SSH library wait to be written, and further lines are dropped. For the first three lines that are dropped, and then for one per five minutes, log4j writes its own "queue is full" notice to the standard output from the thread that logs, which waits for the output like any other write. When the process exits, lines that still wait get at most 2 seconds. Every other logger writes as before, in the same order. A connector with a log configuration of its own is not affected.
- The private key is read before the connection to the bastion is opened, so a key that cannot be read is reported without contacting the bastion.
- The description of the SSH Private Key setting (`ssh_key`) no longer says "RSA PEM format" with an `ssh-keygen` command. It now names the key types and formats that the connector reads and points to SSH Private Key Passphrase. Every connector whose specification has `tunnel_method` gets this text in its generated spec on upgrade, so its expected-spec fixtures change.
- The config errors for a private key that cannot be decrypted with the given passphrase, or that cannot be read, do not contain a Java exception class name. The class name is logged at debug level.

## Version 1.1.1

[#94555](https://github.com/airbytehq/airbyte/pull/94555) — An SSH tunnel no longer closes a forwarded connection after the connector stops reading it for 60 seconds. Apache MINA, which the tunnel uses for I/O, closes a socket once a pending write has made no progress for 60 seconds. On the loopback socket between the JDBC driver and the tunnel, this happened whenever the connector paused a streaming read, for instance while blocked on output to a busy destination, and the driver reported an EOF. Forwarded sockets now have no write timeout, as on a direct connection, and the database's own timeouts still apply. The connection to the SSH server keeps MINA's defaults.

## Version 1.1.0

[#94480](https://github.com/airbytehq/airbyte/pull/94480) — `JdbcUrlParams.parse` takes a `JdbcUrlParams.Enforcement` that decides what happens on Airbyte Cloud when a name is outside the accepted names: `FAIL` refuses the configuration, as 1.0.9 did; `IGNORE_AND_WARN` ignores those names, so they are not in the returned properties, and logs one warning. The warning counts the names but contains no names or values. A name that repeats with different capitalization, for example `loginTimeout=5&LOGINTIMEOUT=6`, is now refused on and off Airbyte Cloud, whatever the enforcement.

#### Breaking changes

##### `JdbcUrlParams.parse(jdbcUrlParams, allowed, featureFlags)` → `parse(jdbcUrlParams, allowed, featureFlags, cloudEnforcement)`

To migrate, pass `JdbcUrlParams.Enforcement.FAIL` to keep the 1.0.9 behavior. To roll an allow list out without failing existing configurations on Airbyte Cloud, pass `IGNORE_AND_WARN`, which ignores names outside the list, and switch to `FAIL` in the connector's next major version.

## Version 1.0.9

[#94327](https://github.com/airbytehq/airbyte/pull/94327) — New `JdbcUrlParams.parse(jdbcUrlParams, allowed, featureFlags)` for the `jdbc_url_params` value. One leading `?` is ignored. A pair without `=` or without a name is refused; values are trimmed and URL-decoded and may contain `=`. On Airbyte Cloud (`FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT`) a name outside both `JdbcUrlParams.GLOBAL_ALLOWED` (empty for now) and the connector's `allowed` list, or a non-ASCII name, is refused; elsewhere every name is accepted. No connector calls it yet.

## Version 1.0.8

[#89632](https://github.com/airbytehq/airbyte/pull/89632) — Bump `sshd-mina` 2.13.2 → 2.20.0 (CVE-2026-77185 and twelve further Apache MINA SSHD advisories), `mina-core` 2.0.27 → 2.0.31 (CVE-2026-41409, CVE-2026-41635, CVE-2026-47065) and `bcprov-jdk18on` 1.78.1 → 1.86 (CVE-2026-8763, CVE-2025-14813, CVE-2026-13506), removing the critical findings Docker Scout reports on every Bulk CDK connector image; no behaviour change expected.
`api` constraints pin `bcpkix-jdk18on` and `bcutil-jdk18on` to 1.86 and `bctls-jdk18on` to 1.86.2 so consumers whose drivers pull the 1.78.x family (snowflake-jdbc) do not end up with bcprov 1.86 next to bcutil 1.78.1, which fails `BouncyCastleProvider` initialisation with `NoSuchFieldError` on `IANAObjectIdentifiers.id_MLDSA44_RSA2048_PSS_SHA256`.

## Version 1.0.7

[#89040](https://github.com/airbytehq/airbyte/pull/89040) — Repo-wide reformat with ktfmt 0.65 (trailing commas on one-per-line parameter and argument lists, blank lines between declarations) and removal of SpotBugs suppressions that 4.10.5 on the K2 compiler no longer needs; no behaviour change.

## Version 1.0.6

[#89031](https://github.com/airbytehq/airbyte/pull/89031) — Kotlin compiler 2.4.21 with K2, KSP 2.3.10, kotlinx-coroutines 1.11.0 and mockk 1.14.11 (lifting the strictly-1.13.13 pin); KSP is now declared per source set (`kspTestFixtures`, `kspIntegrationTest`) because KSP2 no longer applies to every compilation; released alongside extract 1.1.20 and load 1.1.6; no runtime behaviour change.

## Version 1.0.5

[#88992](https://github.com/airbytehq/airbyte/pull/88992) — Bump Micronaut to 4.10.31, Jackson to 2.21.7 (Kotlin runtime 2.1.21), JUnit to 5.14 and SpotBugs to 4.10.5. Remove Dagger and `javax.inject`; the CDK and connectors use `jakarta.inject` only. New `verifyMicronautBeanDefinitions` Gradle task (wired into `check` and before every test task) loads every KSP-generated bean definition so a bean that Micronaut would silently drop fails the build instead.

## Version 1.0.4

Bump Testcontainers to 1.21.4 for Docker API v1.44 negotiation.

## Version 1.0.3

Use AIRBYTE_EDITION env var instead of DEPLOYMENT_MODE for the AIRBYTE_CLOUD_DEPLOYMENT feature flag, matching the platform's current environment variable.

## Version 1.0.2

Improved null handling for array types.

## Version 1.0.1

Bump transitive deps with CVEs in unmaintained json schema lib (mbknor-jackson-jsonschema): upgrade classgraph to 4.8.112 (CVE-2021-47621, XXE) and scala-library to 2.13.9 (CVE-2022-36944, deserialization gadget chain).

## Version 1.0.0

Initial independent release of bulk-cdk-core-base.

This marks the beginning of separate versioning for the base, extract, and load CDK packages.
The base package contains shared foundation code used by both extract (source) and load (destination) connectors.

---

## Historical Entries (Unified Bulk CDK)

The entries below are from the unified bulk CDK before the split into separate packages (base, extract, load).
All changes prior to version 1.0.0 applied to the entire bulk CDK as a single versioned package.

## Version 0.2.1

Revert schema parsing change in `legacy-task-loader` that failed streams when handling empty schemas. Schemas without a `type` field now default to object type again.

## Version 0.2.0

Fully separate `legacy-task-loader` toolkit from `core-load`. Drastically simplify `core-load` by removing legacy abstractions.

## Version 0.1.108

load cdk: DataCoercionSuite tests null character in strings

## Version 0.1.107

base cdk: add utility to start ssh tunnel + return endpoint

## Version 0.1.106

**Load CDK**

* Add `DEFAULT_AIRBYTE_INTERNAL_NAMESPACE` constant to `core-load` table package
* Add README documentation to `legacy-task-loader` and `legacy-task-load-db` toolkits

## Version 0.1.105

load cdk: schema regression tests use .json extension

## Version 0.1.104

**Load CDK**

* Add `legacy-task-loader` toolkit containing CDK 0.1.74 code for connectors not yet migrated to the modern tableSchema API
* Add `useLegacyTaskLoader` option to `airbyteBulkConnector` plugin to automatically include the toolkit and exclude core-load
* Rename `load-db` toolkit to `legacy-task-load-db`
* Revert `load-db` to pre components era (cdk 0.1.52)

## Version 0.1.103

load cdk: add table identifier regression test

## Version 0.1.102

load cdk: add schema regression test

## Version 0.1.101

load cdk: Introduce scope and oauth server uri attributes in iceberg polaris spec

## Version 0.1.100

load cdk: allow override of socket count in dest connectors

## Version 0.1.99

load cdk: Enforce maximum parallelism for final aggregate flushes.

## Version 0.1.98

**Extract CDK**

* Fix a bug causing query limit pull a negative number of rows.

## Version 0.1.97

load cdk: slightly refactor schema mapper suite

## Version 0.1.96

**Extract CDK**

* Allow setting an upper limit for the number of rows pulled in a single query for a sequential partition read.

## Version 0.1.95

load cdk: add schema mapper test suite

## Version 0.1.94

extract cdk: fix trigger table handling of empty change tables

## Version 0.1.93

**Load CDK**

* Add KDoc documentation to core destination interfaces: Aggregate, AggregateFactory and RecordDTO.

## Version 0.1.92

load cdk: datacoercion suite calls ValueCoercer.map

## Version 0.1.91

load cdk: upsert records test uses proper target schema

## Version 0.1.90

load cdk: components tests: data coercion tests cover all data types

## Version 0.1.89

load cdk: components tests: data coercion tests for int+number

## Version 0.1.88

**Load CDK**

* Add CDC_CURSOR_COLUMN_NAME constant.

## Version 0.1.87

**Load CDK**

* Properly call NamespaceMapper before calculating final table names.

## Version 0.1.86

**Load CDK**

* Adds toFinalSchema "escape hatch" for final table schema munging
* Refactored Component test fixtures to require explicit StreamTableSchema creation using TableSchemaFactory

## Version 0.1.85

**Extract CDK**

* Fix CDC partition reader race condition when draining records after debezium shutdown.

## Version 0.1.84

load cdk: Move most DB packages into core. Refactor table schema interface into TableSchemaMapper.

## Version 0.1.83

load cdk: more tests to help guide dependency injection dependency implementations

## Version 0.1.82

load cdk: components tests: more schema evolution testcases

## Version 0.1.81

load cdk: components tests: more coverage on upsert

## Version 0.1.80

**Extract CDK**

* Fix default partition_id value for `CheckpointOnlyPartitionReader`.

## Version 0.1.79

**Extract CDK**

* Support multiple ts precision patterns for ts decoding. Expose `columnMetadataFromResultSet` function in `JdbcMetadataQuerier`.

## Version 0.1.78

load cdk: add basic schema evolution test cases

## Version 0.1.77

**Extract CDK**

* Fix duplicate metadata key in JdbcMetadataQuerier.

## Version 0.1.76

**Load CDK**

* Remove a println from our code generating bad logs

## Version 0.1.75

**Extract CDK**

* Improve handling of debezium engine shutdown.

## Version 0.1.74

load cdk: split up ensureSchemaMatches into smaller functions

## Version 0.1.73

**Load CDK**

* More changes to `IcebergTableSynchronizer` to get BigLake working

## Version 0.1.72

**Extract CDK**

* Fix case sensitivity for table filtering.

## Version 0.1.71

**Load CDK**

* Remove noisy logs.

## Version 0.1.70

**Load CDK**

* Changed: Make getOperation in icebergUtil public

## Version 0.1.69

**Load CDK**

* Changed: Update the IcebergTableSynchronizer to allow for individual update operations commit in preparation for BigLake

## Version 0.1.68

**Load CDK**

* Refactor additional state statistic tracking.

## Version 0.1.67

**Load CDK**

* Fix expectations in basic integration tests related to additional stats.

## Version 0.1.66

**Load CDK**

* Added: Support for reporting of additional stats in destination state messages.
* Changed: Refactor coercer interface to separate out coercion and validation.

## Version 0.1.65

extract cdk: fix bug when getting table metadata that cause timeout

## Version 0.1.64

extract cdk: add table filtering to jdbc connectors

## Version 0.1.63

introduce extract-trigger toolkit for trigger-based CDC

## Version 0.1.62

load cdk: correctly parse empty schemas

## Version 0.1.61

Fix bug related to state messages indexing in the dataflow CDK

## Version 0.1.60

load cdk: extract test-only client

## Version 0.1.59

fix upsert test

## Version 0.1.58

load cdk: log unflushed state diagnostic info
## Version 0.1.57

**Extract CDK**

* **Changed:** Remove unnecesarry metafield decoration from database views streams in CDC mode.

## Version 0.1.56

load cdk: improve component tests

## Version 0.1.55

**Extract CDK**

* **Changed:** Timeout in case of no event comes back from dbz.

## Version 0.1.54

Update temporal type representation for proto format

## Version 0.1.53

**Extract CDK**

* **Changed:** Handle debezium engine shutdown properly with socket.

## Version 0.1.52

**Load CDK**

Refactor database operations interfaces and establish comprehensive TableOperationsSuite component test suite.

## Version 0.1.51

Polaris support in the iceberg configuration.

## Version 0.1.50

Better handle interleaved streams in aggregate publishing.

## Version 0.1.49

**Extract CDK**

* **Changed:** Support nano sec to preserve precision in TimeAccessor.

## Version 0.1.48

**Extract CDK**

* **Changed:** Enable heart beat timeout for CDC sync.

## Version 0.1.47

**Extract CDK**

* **Changed:** Correct encoding of CDC_UPDATED_AT and CDC_DELETED_AT fields in protobuf records.

## Version 0.1.46

Noop: Move stream lifecyle dispatchers to bean factory.

## Version 0.1.45

Noop release. 0.1.44 suspected to have a bad publish.

## Version 0.1.44

Dataflow Load CDK: Set dest stats equal to source stats.

## Version 0.1.43

Dataflow Load CDK: Properly handle interleaved per stream states.

## Version 0.1.42

Dataflow Load CDK: Fixes hang when one of many parallel pipelines fails. Organizes thread pools.

## Version 0.1.41

**Extract CDK**

* **Changed:** Prevent a devision by zero error when a table cannot be partitioned.

## Version 0.1.40

Add gradle task to bump CDK version + add changelog entry

## Version 0.1.39

Minor fixes with stream completion logic + proto conversion in Load CDK.

* **Changed:** Minor fixes with stream completion logic + proto conversion

## Version 0.1.38

Adds stats support for "speed" mode to the Load CDK

## Version 0.1.37

load-s3: S3Client forces path-style access, to enable minio compatibility

## Version 0.1.36

Use dedicated dispatcher for parse+aggregate stage for an individual pipeline + cache column name lookup

## Version 0.1.35

Fix input stream wiring for dockerized acceptance tests

## Version 0.1.34

Moved version declaration from build.gradle to version.properties

## Version 0.1.33

Load CDK: Low-code API destination support for dynamically defined discover objects and operations

## Version 0.1.32

Fix input stream wiring for non-dockerized acceptance tests in Load CDK.

## Version 0.1.31

Extract CDK: Pass WhereNode to FromSample node so we can apply filters to the sample query.

## Version 0.1.30

Add Low-code API destination support for statically defined discover operations

## Version 0.1.29

Load CDK: Use correct field name for generation ID meta column.

## Version 0.1.28

Extract CDK: Protobuf encoding fixes to make various types compatible with load(destination) decoding.

## Version 0.1.27

Allow per-test properties for spec integration test

## Version 0.1.26

Improve load-azure-blob-storage documentation.

## Version 0.1.25

Adds proto support to dataflow. Misc transform package cleanup (developer-facing).

## Version 0.1.24

Adds byte counts to emitted state stats.

## Version 0.1.23

Dataflow CDK fails syncs if there are unflushed states at the end of a sync.

## Version 0.1.22

Add EntraID support to azure-blob-storage.

## Version 0.1.21

Adds basic socket support.

## Version 0.1.20

Fix hard failure edge case in stream initialization for in dataflow cdk lifecycle.

## Version 0.1.18

Update load dataflow package accounts for stream completes and dest stats.

## Version 0.1.17

Run aggregate and flush steps on different dispatchers (default and IO respectively).

## Version 0.1.16

Load CDK: Ensure sequential state emission. Remove flushed state/partition keys.

## Version 0.1.15

Extract CDK logs DB version during Check for all JDBC databases.

## Version 0.1.14

Add agent to Load CDK

## Version 0.1.13

Load CDK: Make the resources being used by the dataflow CDK configurable.

## Version 0.1.12

Load CDK: Add teardown to the dataflow pipeline.

## Version 0.1.11

Add finalization to the dataflow pipeline in Load CDK

## Version 0.1.10

Update the version change check to avoid using deprecated libs.

## Version 0.1.7

Update the log4j to allow us to dynamically set the log level via an env variable

## Version 0.1.6

Load CDK: Add the dataflow pipeline. It is a more comprehensive way to write the ingestion pipeline steps. The new pipeline isn't ready to be use in this version.

## Version 0.1.4

Extract CDK fixes for CDC in socket mode - state, partitioning and full refresh streams.

## Version 0.1.3

## Version 0.1.2

## Version 0.1.1

## Version 0.1.0

Adopted Semantic Versioning (SemVer) for the CDK to provide more meaningful version numbers, requiring the CDK version to be set manually in the build.gradle file.
