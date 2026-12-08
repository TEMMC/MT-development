package com.mt.gnome

import java.io.File
import java.util.concurrent.TimeUnit

/** Runs Linux GUI commands in an isolated mount namespace and exposes the MT-Desk X11 socket. */
internal object LinuxDistroLauncher {
    private const val HOST_SOCKET_DIR = "/data/user/0/com.mt.desktop/files/tmp/.X11-unix"

    private fun root(id: String): String =
        if (id == "alpine") "/data/local/mt-os/distros/alpine" else "/data/local/mt-os/distros/$id"

    private fun displayEnvironment(): String = """
        export HOME=/root USER=root LOGNAME=root
        export XDG_RUNTIME_DIR=/run/user/0
        export DISPLAY=:0
        unset WAYLAND_DISPLAY
        export XDG_SESSION_TYPE=x11
        export GDK_BACKEND=x11
        export QT_QPA_PLATFORM=xcb
        export SDL_VIDEODRIVER=x11
        mkdir -p /run/user/0 /tmp/.X11-unix
        chmod 700 /run/user/0
        chmod 1777 /tmp/.X11-unix
    """.trimIndent()

    fun launchGnomeTerminal(id: String): Pair<Int, String> {
        val command = """
            set -e
            ${displayEnvironment()}
            if command -v xterm >/dev/null 2>&1; then
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux Terminal' -fa Monospace -fs 12 -e /bin/sh -l >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
                terminal_kind='xterm'
            elif command -v gnome-terminal >/dev/null 2>&1; then
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb gnome-terminal --disable-factory >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
                terminal_kind='GNOME Terminal'
            else
                echo 'Neither GNOME Terminal nor xterm is installed'
                exit 127
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo "${'$'}terminal_kind process started"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    /**
     * Starts a nested Wayland compositor on the already validated Android-hosted
     * X11 surface. Weston owns Wayland clients; its Xwayland bridge accepts legacy
     * X11 clients. The Android host remains the outer display transport.
     */
    /** Provision graphics tools in minimal guest root filesystems on first launch. */
    fun ensureGraphicsPackages(id: String, wayland: Boolean): Pair<Int, String> {
        val required = if (wayland) "weston Xwayland openbox tint2 xterm xdpyinfo xsetroot gtk-launch" else "openbox tint2 xterm xdpyinfo xsetroot gtk-launch"
        val packageCommand = when (id) {
            "debian", "ubuntu", "kali" -> "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y " + (if (wayland) "weston xwayland x11-utils x11-xserver-utils openbox tint2 xterm dbus-daemon libgtk-3-bin" else "x11-utils x11-xserver-utils openbox tint2 xterm libgtk-3-bin")
            "alpine" -> "apk update && apk add " + (if (wayland) "weston xwayland xdpyinfo xsetroot openbox tint2 xterm dbus gtk+3" else "xdpyinfo xsetroot openbox tint2 xterm gtk+3")
            "arch" -> "pacman -Sy --noconfirm " + (if (wayland) "weston xorg-xwayland xorg-xdpyinfo xorg-xsetroot openbox tint2 xterm dbus gtk3" else "xorg-xdpyinfo xorg-xsetroot openbox tint2 xterm gtk3")
            "fedora", "rocky" -> "dnf install -y " + (if (wayland) "weston xorg-x11-server-Xwayland xorg-x11-utils xsetroot openbox tint2 xterm dbus-daemon gtk3" else "xorg-x11-utils xsetroot openbox tint2 xterm gtk3")
            "void" -> "xbps-install -Sy " + (if (wayland) "weston xwayland xdpyinfo xsetroot openbox tint2 xterm dbus gtk+3" else "xdpyinfo xsetroot openbox tint2 xterm gtk+3")
            "opensuse" -> "zypper --non-interactive refresh && zypper --non-interactive install " + (if (wayland) "weston xwayland xdpyinfo xsetroot openbox tint2 xterm dbus-1 gtk3-tools" else "xdpyinfo xsetroot openbox tint2 xterm gtk3-tools")
            "gentoo" -> "emerge --sync && emerge --ask=n " + (if (wayland) "gui-wm/weston x11-base/xwayland x11-apps/xdpyinfo x11-apps/xsetroot x11-wm/openbox x11-misc/tint2 x11-terms/xterm sys-apps/dbus x11-libs/gtk+:3" else "x11-apps/xdpyinfo x11-apps/xsetroot x11-wm/openbox x11-misc/tint2 x11-terms/xterm x11-libs/gtk+:3")
            else -> return Pair(127, "Automatic graphics provisioning is not configured for '$id'. Install: $required")
        }
        val check = if (wayland) "command -v weston >/dev/null 2>&1 && command -v Xwayland >/dev/null 2>&1 && command -v openbox >/dev/null 2>&1 && command -v tint2 >/dev/null 2>&1 && command -v xterm >/dev/null 2>&1 && command -v xdpyinfo >/dev/null 2>&1 && command -v xsetroot >/dev/null 2>&1 && command -v gtk-launch >/dev/null 2>&1" else "command -v openbox >/dev/null 2>&1 && command -v tint2 >/dev/null 2>&1 && command -v xterm >/dev/null 2>&1 && command -v xdpyinfo >/dev/null 2>&1 && command -v xsetroot >/dev/null 2>&1 && command -v gtk-launch >/dev/null 2>&1"
        val waylandCheck = if (wayland) listOf(
            "command -v weston >/dev/null 2>&1 || { echo 'Weston is still missing after package installation'; exit 127; }",
            "command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is still missing after package installation'; exit 127; }"
        ).joinToString("\n") else ""
        val command = """
            set -e
            if $check; then
                echo 'Linux graphics dependencies are already installed.'
            else
                echo 'Installing missing Linux graphics dependencies'
                $packageCommand
            fi
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is still missing after package installation'; exit 127; }
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is still missing after package installation'; exit 127; }
            command -v openbox >/dev/null 2>&1 || { echo 'Openbox is still missing after package installation'; exit 127; }
            command -v xterm >/dev/null 2>&1 || { echo 'xterm is still missing after package installation'; exit 127; }
            command -v tint2 >/dev/null 2>&1 || { echo 'tint2 taskbar is still missing after package installation'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is still missing after package installation'; exit 127; }
            $waylandCheck
            echo 'Linux graphics dependencies are ready.'
        """.trimIndent()
        return runCommand(id, command, 1800)
    }

    /**
     * Starts a lightweight X11 window manager on the embedded Termux:X11 server.
     * It manages Linux windows without requiring a nested desktop compositor.
     */
    fun startX11WindowManager(id: String): Pair<Int, String> {
        val command = """
            set -eu
            export HOME=/root USER=root LOGNAME=root DISPLAY=:0
            unset WAYLAND_DISPLAY XAUTHORITY
            command -v openbox >/dev/null 2>&1 || { echo 'Openbox is not installed'; exit 127; }
            command -v tint2 >/dev/null 2>&1 || { echo 'tint2 taskbar is not installed'; exit 127; }
            xsetroot -solid '#172033'
            if ! ps -A | grep -q '[o]penbox'; then
                nohup openbox --sm-disable >/tmp/mt-openbox.log 2>&1 </dev/null &
            else
                echo 'Openbox already running'
            fi
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! ps -A | grep -q '[t]int2'; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            else
                echo 'Tint2 taskbar already running'
            fi
            sleep 1
            if ! ps -A | grep -q '[o]penbox'; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo 'Openbox and XFCE-style top taskbar are running.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /tmp/mt-openbox.pid 2>/dev/null || true)
                if [ -n "${'
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}old_pid" ] && kill -0 "${'
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}old_pid" 2>/dev/null; then
                    wm_pid="${'
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}old_pid"
                    echo "Openbox already running (PID ${'
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}wm_pid)"
                fi
            fi
            if [ -z "${'
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}wm_pid" ]; then
                xsetroot -solid '#172033'
                nohup openbox --sm-disable >/tmp/mt-openbox.log 2>&1 </dev/null &
                wm_pid=${'
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
                echo "${'
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}wm_pid" > /tmp/mt-openbox.pid
            fi
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            if ! pgrep -x tint2 >/dev/null 2>&1; then
                nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            fi
            sleep 1
            if ! kill -0 "${'$'}wm_pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'$'}wm_pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" > /run/user/0/mt-openbox.pid
            mkdir -p /root/.config/tint2
            cat > /root/.config/tint2/tint2rc <<'MTTINT2'
            panel_items = T
            panel_position = top center horizontal
            panel_size = 100% 34
            panel_margin = 0 0
            panel_padding = 5 3 5
            panel_background_id = 1
            rounded = 0
            border_width = 0
            background_color = #202838 92
            border_color = #202838 0
            taskbar_mode = multi_desktop
            taskbar_padding = 3 2 3
            taskbar_background_id = 0
            taskbar_active_background_id = 2
            taskbar_name = 0
            task_icon = 1
            task_text = 1
            task_width = 180
            task_centered = 0
            taskbar_sort_order = none
            urgent_nb_of_blink = 7
            MTTINT2
            nohup tint2 -c /root/.config/tint2/tint2rc >/tmp/mt-tint2.log 2>&1 </dev/null &
            sleep 1
            if ! kill -0 "${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null; then
                cat /tmp/mt-openbox.log 2>/dev/null || true
                echo 'Openbox exited during startup'
                exit 1
            fi
            echo "Openbox and XFCE-style top taskbar are running (PID ${'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid)"
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    /** Proves that the Android Xorg socket accepts a real client, not just that it exists. */
    fun checkX11Display(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /tmp/.X11-unix/X0 || { echo 'The Android X11 Unix socket is not mounted inside Linux'; exit 125; }
            command -v xdpyinfo >/dev/null 2>&1 || { echo 'xdpyinfo is missing'; exit 127; }
            command -v xsetroot >/dev/null 2>&1 || { echo 'xsetroot is missing'; exit 127; }
            unset WAYLAND_DISPLAY XAUTHORITY
            export DISPLAY=:0
            xdpyinfo -display :0 >/tmp/mt-desk-x11-probe.log 2>&1 || {
                cat /tmp/mt-desk-x11-probe.log 2>/dev/null || true
                echo 'The Android Xorg server did not accept a Linux X11 client connection.'
                exit 1
            }
            grep -E 'vendor string:|dimensions:' /tmp/mt-desk-x11-probe.log || true
            xsetroot -solid '#172033'
            echo 'Android-hosted X11 display accepted a real X11 client and root-window draw request.'
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}old_pid" ] || kill "${'$'}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'$'}!
            echo "${'$'}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'$'}i" -lt 60 ]; do
                if ! kill -0 "${'$'}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'$'}i" -lt 40 ]; do
                xdisplay=${'$'}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'$'}xdisplay" ]; then
                    echo "${'$'}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'$'}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'$'}weston_pid)"
            echo "Xwayland bridge ready on ${'$'}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'$'}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'$'}pid" ] || kill "${'$'}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            pid=${'$'}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'$'}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'$'}pid)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String, terminal: Boolean = false, exec: String = ""): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'$'}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val cleanExec = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()
        val terminalCommand = "exec " + cleanExec
        val command = """
            set -e
            ${displayEnvironment()}
            if [ "${terminal}" = "true" ]; then
                [ -n "${cleanExec}" ] || { echo 'Terminal desktop entry has no Exec command'; exit 2; }
                command -v xterm >/dev/null 2>&1 || { echo 'xterm is not installed'; exit 127; }
                nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb xterm -title 'MT-Desk Linux terminal' -e /bin/sh -lc ${quote(terminalCommand)} >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
                if command -v dbus-run-session >/dev/null 2>&1; then
                    nohup dbus-run-session -- env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                else
                    nohup env DISPLAY=:0 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb SDL_VIDEODRIVER=x11 gtk-launch '${safe}' >/tmp/mt-desk-app.log 2>&1 </dev/null &
                fi
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested: ${safe} (DISPLAY=${'$'}DISPLAY)"
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
