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
    private val bus = GuestService(proot, "session-bus", "exec dbus-daemon --session --address=$ADDRESS --nofork --nopidfile", ended = keyring::restart, localized = true)

    private val x11 = GuestService(proot, "x11", X11, { hasX11(rootfs) }, localized = true)

    private val pipewire = GuestService(proot, "pipewire", "$AFTER_BUS exec pipewire", { hasScreencast(rootfs) })

    private val sessionManager = GuestService(proot, "wireplumber", "$AFTER_PIPEWIRE exec wireplumber", { hasScreencast(rootfs) })

    private val system =
        GuestService(proot, "system-bus", "mkdir -p /run/dbus; rm -f ${LinuxServices.SYSTEM_BUS}; exec dbus-daemon --config-file=${LinuxServices.SYSTEM_BUS_CONFIG} --nofork --nopidfile")

    private val services = listOf(bus, system, keyring, agent, pipewire, sessionManager)

    fun start() = services.forEach(GuestService::start)

    fun startWindows() = x11.start()

    fun stop() = (services + x11).forEach(GuestService::stop)

    fun managed(): List<Managed> =
        listOf(
            Managed.text(File(rootfs, LinuxServices.SYSTEM_BUS_CONFIG.removePrefix("/")), Policy.Owned) { LinuxServices.SYSTEM_BUS_TEXT },
            Managed.text(File(rootfs, "etc/wireplumber/wireplumber.conf.d/50-omalauncher.conf"), Policy.Owned) { WIREPLUMBER },
            Managed.text(File(rootfs, "usr/share/xdg-desktop-portal/portals/omalauncher.portal"), Policy.Owned) { PORTAL },
            Managed.text(File(rootfs, "usr/share/xdg-desktop-portal/omalauncher-portals.conf"), Policy.Owned) { PORTALS },
            Managed.text(File(rootfs, "etc/ssh/ssh_config.d/20-omalauncher.conf"), Policy.Seeded) {
                "# omalauncher: a key's passphrase is asked for once, then ssh-agent holds the key until Linux stops\nAddKeysToAgent yes\n"
            },
        )

    companion object {
        /** DBUS_SESSION_BUS_ADDRESS in the guest: where systemd puts a user's bus, so what looks there without asking finds it too. */
        const val ADDRESS = "unix:path=${Proot.GUEST_RUNTIME_DIR}/bus"

        const val AFTER_BUS = "n=0; while [ ! -S ${Proot.GUEST_RUNTIME_DIR}/bus ] && [ \$n -lt 100 ]; do sleep 0.1; n=\$((n+1)); done;"

        const val SSH_AGENT = "${Proot.GUEST_RUNTIME_DIR}/ssh-agent.socket"

        const val PIPEWIRE = "${Proot.GUEST_RUNTIME_DIR}/pipewire-0"

        private const val AFTER_PIPEWIRE = "n=0; while [ ! -S $PIPEWIRE ] && [ \$n -lt 100 ]; do sleep 0.1; n=\$((n+1)); done;"

        private const val WIREPLUMBER = "wireplumber.profiles = {\n  main = {\n    monitor.alsa = disabled\n    monitor.alsa-midi = disabled\n    monitor.bluez = disabled\n    monitor.bluez.midi = disabled\n    monitor.libcamera = disabled\n  }\n}\n"

        private const val PORTAL = "[portal]\nDBusName=${dev.omalauncher.dbus.ScreenCast.NAME}\nInterfaces=${dev.omalauncher.dbus.ScreenCast.IFACE};\n"

        private const val PORTALS = "[preferred]\ndefault=gtk\norg.freedesktop.impl.portal.Secret=oo7-portal\n${dev.omalauncher.dbus.ScreenCast.IFACE}=omalauncher\n"

        fun hasScreencast(rootfs: File) = File(rootfs, "usr/bin/wireplumber").isFile && File(rootfs, "usr/lib/gstreamer-1.0/libgstpipewire.so").isFile

        private const val SECRETS = "/usr/lib/oo7-daemon"
        private const val KEYRING = ".local/share/keyrings/v1/login.keyring"

        fun hasSecrets(rootfs: File) = File(rootfs, SECRETS.removePrefix("/")).isFile

        private const val X11_SOCKET = "/tmp/.X11-unix/X0"

        const val X11_DISPLAY = ":0"

        private const val X11 =
            "mkdir -p /tmp/.X11-unix; rm -f $X11_SOCKET /tmp/.X0-lock; " +
                "for v in \$(env | sed -n 's/^\\([A-Za-z_][A-Za-z_0-9]*\\)=.*/\\1/p'); do set -- \"\$@\" -E \"\$v\"; done; " +
                "exec systemd-socket-activate \"\$@\" --listen=$X11_SOCKET xwayland-satellite $X11_DISPLAY -listenfd 3"

        fun hasX11(rootfs: File) = File(rootfs, "usr/bin/xwayland-satellite").isFile && File(rootfs, "usr/bin/Xwayland").isFile

        fun hasSsh(rootfs: File) = File(rootfs, "usr/bin/ssh-agent").isFile
    }
}
