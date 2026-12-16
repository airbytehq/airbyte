/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.testcontainers.TestContainerFactory
import io.airbyte.cdk.testcontainers.innerAddress
import io.airbyte.cdk.testcontainers.outerAddress
import jakarta.inject.Singleton
import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.images.builder.ImageFromDockerfile
import org.testcontainers.utility.DockerImageName

/**
 * Wraps a container which runs an SSH bastion, a.k.a. jump server. This is useful to test SSH
 * tunneling features.
 */
@Singleton
@JvmInline
value class SshBastionContainer
private constructor(
    val container: GenericContainer<*>,
) : AutoCloseable {
    constructor(
        network: Network? = null,
        tunnelingToHostPort: Int? = null,
    ) : this(exclusive(network, tunnelingToHostPort))

    /**
     * With [hostCertificate] set, the bastion also presents a host certificate for each of its host
     * keys, signed by the certificate authority whose public key is [hostCaPublicKey] and valid for
     * the names and addresses of [innerAddress] and [outerAddress].
     */
    constructor(
        network: Network?,
        tunnelingToHostPort: Int?,
        hostCertificate: Boolean,
    ) : this(
        exclusive(network, tunnelingToHostPort).also {
            if (hostCertificate) installHostCertificates(it)
        },
    )

    val key: String
        get() = container.execInContainer("cat", "var/bastion/id_rsa").stdout

    /**
     * The bastion's host public keys, one `<key type> <base64 key> <comment>` line per key (RSA,
     * ECDSA and Ed25519), as `ssh-keyscan` would print them without the host field. It can be used
     * as it is as the value of the Trusted Host Keys setting. The keys are made when the container
     * starts, so every container has its own.
     */
    val hostPublicKeys: String
        get() = execOrThrow(container, "cat /etc/ssh/ssh_host_*_key.pub")

    /**
     * The public key of the test certificate authority for host certificates, as one `<key type>
     * <base64 key> <comment>` line. It can be used as it is as the value of the Trusted Host CA
     * Keys setting. The bastion only presents a certificate signed by it when the container was
     * created with `hostCertificate = true`.
     */
    val hostCaPublicKey: String
        get() = execOrThrow(container, "cat $HOST_CA_KEY_FILE.pub")

    val innerKeyAuthTunnelMethod: SshKeyAuthTunnelMethod
        get() =
            container.innerAddress().let {
                SshKeyAuthTunnelMethod(it.hostName, it.port, SSH_USER, key)
            }

    val outerKeyAuthTunnelMethod: SshKeyAuthTunnelMethod
        get() =
            container.outerAddress().let {
                SshKeyAuthTunnelMethod(it.hostName, it.port, SSH_USER, key)
            }

    val innerPasswordAuthTunnelMethod: SshPasswordAuthTunnelMethod
        get() =
            container.innerAddress().let {
                SshPasswordAuthTunnelMethod(it.hostName, it.port, SSH_USER, SSH_PASSWORD)
            }

    val outerPasswordAuthTunnelMethod: SshPasswordAuthTunnelMethod
        get() =
            container.outerAddress().let {
                SshPasswordAuthTunnelMethod(it.hostName, it.port, SSH_USER, SSH_PASSWORD)
            }

    override fun close() {
        container.close()
    }

    companion object {
        init {
            TestContainerFactory.register("bastion-test") { _: DockerImageName ->
                val image: ImageFromDockerfile =
                    ImageFromDockerfile("bastion-test")
                        .withFileFromClasspath("Dockerfile", "bastion/Dockerfile")
                GenericContainer<_>(image).withExposedPorts(22)
            }
        }

        fun exclusive(
            network: Network?,
            tunnelingToHostPort: Int?,
        ): GenericContainer<*> {
            val imageName: DockerImageName = DockerImageName.parse("bastion-test")
            if (tunnelingToHostPort != null) {
                Testcontainers.exposeHostPorts(tunnelingToHostPort)
            }
            if (network == null) {
                return TestContainerFactory.exclusive(imageName)
            }
            return TestContainerFactory.exclusive(
                imageName,
                TestContainerFactory.newModifier("withNetwork") { it.withNetwork(network) },
            )
        }

        private const val HOST_CA_KEY_FILE = "/var/bastion/host_ca"

        /**
         * Signs every host key with the test certificate authority, tells sshd to present the
         * certificates, restarts it and waits until it does present one.
         */
        private fun installHostCertificates(container: GenericContainer<*>) {
            val principals: String =
                setOf(
                        container.host,
                        container.innerAddress().hostName,
                        "localhost",
                        "127.0.0.1",
                    )
                    .joinToString(",")
            execOrThrow(
                container,
                """
                set -e
                for key in /etc/ssh/ssh_host_*_key.pub; do
                  ssh-keygen -q -s $HOST_CA_KEY_FILE -h -I test-container-bastion -n '$principals' "${'$'}key"
                  echo "HostCertificate ${'$'}{key%.pub}-cert.pub" >> /etc/ssh/sshd_config
                done
                kill -HUP "${'$'}(cat /run/sshd.pid)"
                for attempt in ${'$'}(seq 100); do
                  if ssh-keyscan -c -p 22 127.0.0.1 2>/dev/null | grep -q -- '-cert-v01@openssh.com'; then
                    exit 0
                  fi
                  sleep 0.1
                done
                echo 'sshd does not present a host certificate' >&2
                exit 1
                """
                    .trimIndent(),
            )
        }

        private fun execOrThrow(container: GenericContainer<*>, script: String): String {
            val result = container.execInContainer("sh", "-c", script)
            check(result.exitCode == 0) {
                "Command failed in the bastion container (exit code ${result.exitCode}): " +
                    result.stderr
            }
            return result.stdout
        }

        const val SSH_USER: String = "sshuser"
        const val SSH_PASSWORD: String = "secret"
    }
}
