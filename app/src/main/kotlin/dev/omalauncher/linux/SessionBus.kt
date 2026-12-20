package dev.omalauncher.linux

import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import java.io.File

/**
 * What a desktop's login starts for a session, which the guest has no login for: the D-Bus session bus, where GTK
 * apps and Chromium look for the portals and the settings an app's windows share, the Secret Service that keeps
 * passwords, and ssh's agent. They run for as long as Linux does, at the addresses [Proot] puts into every guest
 * command's environment.
 */
class SessionBus(
    proot: Proot,
) {
    private val rootfs = proot.rootfs
    private val key = KeyringKey(File(proot.filesDir, "linux-keyring.key"), File(proot.home, KEYRING))

    private val keyring = GuestService(proot, "keyring", "$AFTER_BUS exec $SECRETS --login", { hasSecrets(rootfs) }, input = key::read)
    private val agent = GuestService(proot, "ssh-agent", "rm -f $SSH_AGENT; exec ssh-agent -D -a $SSH_AGENT", { hasSsh(rootfs) })
    private val bus = GuestService(proot, "session-bus", "exec dbus-daemon --session --address=$ADDRESS --nofork --nopidfile", ended = keyring::restart)

    private val services = listOf(bus, keyring, agent)

    fun start() = services.forEach(GuestService::start)

    fun stop() = services.forEach(GuestService::stop)

    fun managed(): List<Managed> =
        listOf(
            Managed.text(File(rootfs, "etc/ssh/ssh_config.d/20-omalauncher.conf"), Policy.Seeded) {
                "# omalauncher: a key's passphrase is asked for once, then ssh-agent holds the key until Linux stops\nAddKeysToAgent yes\n"
            },
        )

    companion object {
        /** DBUS_SESSION_BUS_ADDRESS in the guest: where systemd puts a user's bus, so what looks there without asking finds it too. */
        const val ADDRESS = "unix:path=${Proot.GUEST_RUNTIME_DIR}/bus"

        const val AFTER_BUS = "n=0; while [ ! -S ${Proot.GUEST_RUNTIME_DIR}/bus ] && [ \$n -lt 100 ]; do sleep 0.1; n=\$((n+1)); done;"

        const val SSH_AGENT = "${Proot.GUEST_RUNTIME_DIR}/ssh-agent.socket"

        private const val SECRETS = "/usr/lib/oo7-daemon"
        private const val KEYRING = ".local/share/keyrings/v1/login.keyring"

        fun hasSecrets(rootfs: File) = File(rootfs, SECRETS.removePrefix("/")).isFile

        fun hasSsh(rootfs: File) = File(rootfs, "usr/bin/ssh-agent").isFile
    }
}
