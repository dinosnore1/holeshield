package com.dino.holeshield

import java.awt.Component
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import javax.swing.JOptionPane

/** OS integration: autostart, DNS setup hints and privileged relaunch. */
object SystemIntegration {

    @JvmStatic
    fun launchCommand(): String {
        val java = System.getProperty("java.home") + File.separator + "bin" +
            File.separator + (if (AppDirs.isWindows()) "java.exe" else "java")
        val jar = currentJar()
        if (jar != null && File(java).isFile) {
            return quote(java) + " -jar " + quote(jar)
        }
        val command = ProcessHandle.current().info().command().orElse("")
        if (command.isNotEmpty()) return quote(command)
        return if (jar == null) quote(java) else quote(java) + " -jar " + quote(jar)
    }

    private fun currentJar(): String? {
        try {
            val source = SystemIntegration::class.java.protectionDomain?.codeSource
                ?: return null
            val file = File(source.location.toURI())
            if (file.isFile && file.name.endsWith(".jar")) {
                return file.absolutePath
            }
        } catch (ignored: Exception) {
        }
        return null
    }

    @JvmStatic
    fun setLaunchAtLogin(enabled: Boolean) {
        if (AppDirs.isMac()) {
            val file = File(
                System.getProperty("user.home"),
                "Library/LaunchAgents/com.dino.holeshield.desktop.plist",
            )
            if (!enabled) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            val plist = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" " +
                "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n" +
                "<plist version=\"1.0\"><dict>\n" +
                "  <key>Label</key><string>com.dino.holeshield.desktop</string>\n" +
                "  <key>ProgramArguments</key><array>\n" +
                "    <string>/bin/sh</string><string>-c</string>\n" +
                "    <string>" + xml(launchCommand() + " --minimized") + "</string>\n" +
                "  </array>\n" +
                "  <key>RunAtLoad</key><true/>\n" +
                "  <key>KeepAlive</key><false/>\n" +
                "</dict></plist>\n"
            write(file, plist)
        } else if (AppDirs.isWindows()) {
            try {
                if (enabled) {
                    ProcessBuilder(
                        "reg", "add",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                        "/v", "HoleShield", "/t", "REG_SZ", "/d",
                        launchCommand() + " --minimized", "/f",
                    ).start().waitFor()
                } else {
                    ProcessBuilder(
                        "reg", "delete",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                        "/v", "HoleShield", "/f",
                    ).start().waitFor()
                }
            } catch (ignored: Exception) {
            }
        } else {
            val file = File(
                System.getProperty("user.home"),
                ".config/autostart/holeshield.desktop",
            )
            if (!enabled) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            val entry = "[Desktop Entry]\n" +
                "Type=Application\n" +
                "Name=Hole Shield\n" +
                "Comment=Local DNS filtering\n" +
                "Exec=" + launchCommand() + " --minimized\n" +
                "Terminal=false\n" +
                "X-GNOME-Autostart-enabled=true\n"
            write(file, entry)
        }
    }

    private fun write(file: File, text: String) {
        try {
            FileOutputStream(file).use { out ->
                out.write(text.toByteArray(StandardCharsets.UTF_8))
            }
        } catch (ignored: Exception) {
        }
    }

    @JvmStatic
    fun dnsCommands(port: Int): MutableList<String> {
        val commands = ArrayList<String>()
        if (AppDirs.isMac()) {
            commands.add("# Point this Mac at Hole Shield (run in Terminal)")
            commands.add("sudo networksetup -setdnsservers \"Wi-Fi\" 127.0.0.1")
            commands.add("# Restore automatic DNS")
            commands.add("sudo networksetup -setdnsservers \"Wi-Fi\" Empty")
        } else if (AppDirs.isWindows()) {
            commands.add("# Point this PC at Hole Shield (admin PowerShell)")
            commands.add("netsh interface ip set dns name=\"Wi-Fi\" static 127.0.0.1")
            commands.add("# Restore automatic DNS")
            commands.add("netsh interface ip set dns name=\"Wi-Fi\" dhcp")
        } else {
            commands.add("# Point this machine at Hole Shield")
            commands.add("sudo resolvectl dns <interface> 127.0.0.1")
            commands.add("sudo resolvectl flush-caches")
            commands.add("# Restore automatic DNS")
            commands.add("sudo resolvectl revert <interface>")
        }
        commands.add("")
        commands.add("# Test the resolver")
        commands.add("dig @127.0.0.1 -p $port example.com")
        return commands
    }

    @JvmStatic
    fun dnsCommandText(port: Int): String = dnsCommands(port).joinToString("\n")

    @JvmStatic
    fun copy(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard
            .setContents(StringSelection(text), null)
    }

    /**
     * Relaunches the app with administrator rights on macOS/Linux. The caller
     * must stop services and release the instance lock first.
     */
    @JvmStatic
    fun relaunchAsAdmin(extraArgs: String?): Boolean {
        return try {
            val command = launchCommand() + " --replace " + (extraArgs ?: "")
            if (AppDirs.isMac()) {
                val script = "do shell script " + appleScriptQuote(
                    "nohup $command >/tmp/holeshield-desktop.log 2>&1 &",
                ) + " with administrator privileges"
                ProcessBuilder("osascript", "-e", script).start()
                return true
            }
            if (AppDirs.isLinux()) {
                ProcessBuilder(
                    "pkexec", "sh", "-c",
                    "nohup $command >/tmp/holeshield-desktop.log 2>&1 &",
                ).start()
                return true
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    @JvmStatic
    fun showError(parent: Component?, message: String) {
        JOptionPane.showMessageDialog(
            parent, message, "Hole Shield",
            JOptionPane.ERROR_MESSAGE,
        )
    }

    private fun appleScriptQuote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun quote(value: String?): String {
        if (value == null) return ""
        if (!value.contains(' ') && !value.contains('"')) return value
        return "\"" + value.replace("\"", "\\\"") + "\""
    }

    private fun xml(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
