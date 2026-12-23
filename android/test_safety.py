#!/usr/bin/env python3
"""Проверки, что Android-приложение не выходит за локальный SOCKS.

Не запускает прокси и не печатает содержимое config.json.
"""

import hashlib
import json
import re
import struct
import subprocess
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
APP = ANDROID / "app" / "src" / "main"
MANIFEST = APP / "AndroidManifest.xml"
CONFIG = ROOT / "resources" / "config.json"
ENGINE = ROOT / "libs" / "ghostwire" / "android" / "arm64-v8a" / "libghostwire.so"
NS = {"a": "http://schemas.android.com/apk/res/android"}
HOST_OUT = ANDROID / "build" / "host-test"

ENGINE_SHA256 = "02a365a0b97d5eab716997a887ee747d543ca086b7024d51090108fffc699692"
TARBALL_SHA256 = "18e784bf294988ccf3184a08d299b055ebf8e321b7f233a3672378ae70f70b39"
ALLOWED_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
}
JNI_SYMBOLS = {
    "ghostwire_proxy_create_from_file",
    "ghostwire_proxy_free",
    "ghostwire_proxy_start",
    "ghostwire_proxy_stop",
    "ghostwire_proxy_get_state",
    "ghostwire_proxy_get_stats",
}
EXPORTED_ENGINE_SYMBOLS = JNI_SYMBOLS | {
    "ghostwire_proxy_create",
    "ghostwire_proxy_get_stats",
}
FORBIDDEN_SOURCE = (
    "VpnService",
    "BIND_VPN_SERVICE",
    "BIND_ACCESSIBILITY_SERVICE",
    "BIND_NOTIFICATION_LISTENER_SERVICE",
    "DEVICE_ADMIN",
    "QUERY_ALL_PACKAGES",
    "REQUEST_INSTALL_PACKAGES",
    "WRITE_SECURE_SETTINGS",
    "READ_EXTERNAL_STORAGE",
    "MANAGE_EXTERNAL_STORAGE",
    "MEDIA_PROJECTION",
    "0.0.0.0",
    "Runtime.getRuntime",
    "ProcessBuilder",
    "WebView",
    "DexClassLoader",
    "HttpURLConnection",
    "MODE_WORLD_READABLE",
    "MODE_WORLD_WRITEABLE",
    "addJavascriptInterface",
    "setJavaScriptEnabled",
    "registerReceiver",
    "FLAG_MUTABLE",
    "dataExtractionRules",
    "fullBackupContent",
    "setReadable(true, false)",
    "setWritable(true, false)",
    "getExternalStorage",
    "getExternalFilesDir",
)

PT_LOAD = 1
PT_DYNAMIC = 2
PT_INTERP = 3
PT_GNU_STACK = 0x6474E551
PT_GNU_RELRO = 0x6474E552
PF_X = 1
PF_W = 2
DT_NEEDED = 1
DT_STRTAB = 5
DT_RPATH = 15
DT_TEXTREL = 22
DT_RUNPATH = 29
DT_FLAGS = 30
DT_FLAGS_1 = 0x6FFFFFFB
DF_BIND_NOW = 0x8
DF_1_NOW = 0x1


def android_attr(node, name):
    return node.get(f"{{{NS['a']}}}{name}")


def parse_elf(path):
    data = path.read_bytes()
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise AssertionError("engine is not a little-endian ELF64")
    if struct.unpack_from("<H", data, 18)[0] != 183:
        raise AssertionError("engine is not AArch64")
    phoff = struct.unpack_from("<Q", data, 32)[0]
    phentsize, phnum = struct.unpack_from("<HH", data, 54)
    phdrs = []
    for index in range(phnum):
        offset = phoff + index * phentsize
        p_type, p_flags = struct.unpack_from("<II", data, offset)
        p_offset, p_vaddr, _, p_filesz, _, p_align = struct.unpack_from("<QQQQQQ", data, offset + 8)
        phdrs.append({
            "type": p_type,
            "flags": p_flags,
            "offset": p_offset,
            "vaddr": p_vaddr,
            "filesz": p_filesz,
            "align": p_align,
        })
    return data, phdrs


def vaddr_offset(phdrs, vaddr):
    for header in phdrs:
        if header["type"] == PT_LOAD and header["vaddr"] <= vaddr < header["vaddr"] + header["filesz"]:
            return header["offset"] + (vaddr - header["vaddr"])
    raise AssertionError("dynamic vaddr is not in a load segment")


def dynamic_entries(data, phdrs):
    dynamic = next(header for header in phdrs if header["type"] == PT_DYNAMIC)
    entries = []
    position = dynamic["offset"]
    end = position + dynamic["filesz"]
    while position + 16 <= end:
        tag, value = struct.unpack_from("<qQ", data, position)
        position += 16
        if tag == 0:
            break
        entries.append((tag, value))
    return entries


def dynamic_string(data, phdrs, entries, offset):
    strtab = dict(entries)[DT_STRTAB]
    start = vaddr_offset(phdrs, strtab + offset)
    end = data.index(b"\x00", start)
    return data[start:end].decode("ascii")


class SafetyTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = ET.parse(MANIFEST).getroot()
        cls.manifest_text = MANIFEST.read_text(encoding="utf-8")
        cls.sources = "\n".join(
            path.read_text(encoding="utf-8")
            for path in APP.rglob("*")
            if path.suffix in {".java", ".xml", ".c"}
        )
        cls.service = (APP / "java/com/momentics/ghostwire/GhostWireService.java").read_text(encoding="utf-8")
        cls.activity = (APP / "java/com/momentics/ghostwire/MainActivity.java").read_text(encoding="utf-8")
        cls.native = (APP / "java/com/momentics/ghostwire/GhostWireNative.java").read_text(encoding="utf-8")
        cls.jni = (APP / "cpp/ghostwire_jni.c").read_text(encoding="utf-8")
        cls.gradle = (ANDROID / "app/build.gradle.kts").read_text(encoding="utf-8")

    def test_permissions_are_only_the_allowlist(self):
        found = {
            android_attr(node, "name")
            for node in self.manifest.findall("uses-permission")
        }
        self.assertEqual(found, ALLOWED_PERMISSIONS)
        self.assertEqual(len(self.manifest.findall("uses-permission")), 7)
        self.assertIsNone(self.manifest.find("uses-permission-sdk-23"))
        self.assertIsNone(self.manifest.find("permission"))

    def test_backup_stays_off_without_android_12_override(self):
        application = self.manifest.find("application")
        self.assertEqual(android_attr(application, "allowBackup"), "false")
        self.assertEqual(android_attr(application, "hasFragileUserData"), "false")
        self.assertIsNone(android_attr(application, "directBootAware"))
        self.assertIsNone(android_attr(application, "persistent"))
        self.assertIsNone(android_attr(application, "dataExtractionRules"))
        self.assertIsNone(android_attr(application, "fullBackupContent"))
        self.assertNotIn("dataExtractionRules", self.manifest_text)
        self.assertEqual(self.manifest_text.count('allowBackup="false"'), 1)
        self.assertNotIn('allowBackup="true"', self.manifest_text)

    def test_java_network_cannot_leave_cleartext_or_user_cas(self):
        application = self.manifest.find("application")
        self.assertEqual(android_attr(application, "usesCleartextTraffic"), "false")
        self.assertEqual(android_attr(application, "networkSecurityConfig"), "@xml/network_security_config")
        rules = (APP / "res/xml/network_security_config.xml").read_text(encoding="utf-8")
        self.assertIn('cleartextTrafficPermitted="false"', rules)
        self.assertIn('src="system"', rules)
        self.assertNotIn('src="user"', rules)
        self.assertNotIn("cleartextTrafficPermitted=\"true\"", rules)

    def test_no_boot_vpn_or_extra_components(self):
        application = self.manifest.find("application")
        receivers = application.findall("receiver")
        self.assertEqual(len(receivers), 1)
        receiver = receivers[0]
        self.assertEqual(android_attr(receiver, "exported"), "true")
        actions = [android_attr(node, "name") for node in receiver.findall("intent-filter/action")]
        self.assertEqual(actions, [
            "android.intent.action.BOOT_COMPLETED",
            "android.intent.action.MY_PACKAGE_REPLACED",
        ])
        boot = (APP / "java/com/momentics/ghostwire/BootReceiver.java").read_text(encoding="utf-8")
        self.assertLess(boot.index("isEnabled"), boot.index("startForegroundService"))
        self.assertNotIn("GhostWireNative", boot)
        self.assertNotIn("setEnabled", boot)
        give_up = self.service.split("void giveUp", 1)[1].split("void showForeground", 1)[0]
        self.assertIn("setEnabled(this, false)", give_up)
        watch = self.service.split("void watchOnce()", 1)[1].split("void scheduleWatch", 1)[0]
        self.assertLess(watch.index("ProxyState.DEGRADED"), watch.index("this::startProxy"))
        self.assertIn("registerDefaultNetworkCallback", self.service)
        self.assertIn("unregisterNetworkCallback", self.service)
        self.assertNotIn("bindProcessToNetwork", self.service)
        self.assertNotIn("setOutboundNetwork", self.sources)
        self.assertNotIn("loopbackConnects", self.sources)
        relay = (APP / "java/com/momentics/ghostwire/SocksRelay.java").read_text(encoding="utf-8")
        self.assertIn("ServerSocket", relay)
        self.assertIn("127, 0, 0, 1", relay)
        self.assertNotIn("0.0.0.0", relay)
        others = self.sources.replace(relay, "")
        self.assertNotIn("ServerSocket", others)
        recycle = self.service.split("void recycleForNetwork()", 1)[1].split("ConnectivityManager connectivity()", 1)[0]
        self.assertIn("releaseHandle()", recycle)
        self.assertIn("startProxy()", recycle)
        self.assertNotIn("setEnabled", recycle)
        self.assertNotIn("deletePrivateFiles", recycle)
        self.assertIsNone(application.find("provider"))
        self.assertEqual(len(application.findall("activity")), 1)
        self.assertEqual(len(application.findall("service")), 1)
        self.assertIsNone(android_attr(self.manifest, "sharedUserId"))
        self.assertIsNone(android_attr(application, "sharedUserId"))
        self.assertIsNone(android_attr(application, "debuggable"))
        self.assertEqual(android_attr(self.manifest, "installLocation"), "internalOnly")
        for token in FORBIDDEN_SOURCE:
            self.assertNotIn(token, self.sources, token)

    def test_service_is_private_and_activity_is_only_a_launcher(self):
        service = self.manifest.find("application/service")
        self.assertEqual(android_attr(service, "exported"), "false")
        self.assertEqual(android_attr(service, "foregroundServiceType"), "specialUse")
        self.assertEqual(android_attr(service, "stopWithTask"), "false")
        self.assertIsNone(service.find("intent-filter"))
        activity = self.manifest.find("application/activity")
        self.assertEqual(android_attr(activity, "exported"), "true")
        self.assertEqual(android_attr(activity, "taskAffinity"), "")
        self.assertEqual(android_attr(activity, "allowTaskReparenting"), "false")
        self.assertEqual(android_attr(activity, "launchMode"), "singleTask")
        actions = [android_attr(node, "name") for node in activity.findall("intent-filter/action")]
        categories = [android_attr(node, "name") for node in activity.findall("intent-filter/category")]
        self.assertEqual(actions, ["android.intent.action.MAIN"])
        self.assertEqual(categories, ["android.intent.category.LAUNCHER"])
        self.assertEqual(self.manifest_text.count('exported="true"'), 2)
        self.assertEqual(self.manifest_text.count('exported="false"'), 1)

    def test_opening_the_screen_does_not_load_native_code(self):
        self.assertNotIn("GhostWireNative", self.activity)
        self.assertNotIn("loadLibrary", self.activity)
        self.assertNotIn("loadLibrary", (APP / "java/com/momentics/ghostwire/ProxyState.java").read_text(encoding="utf-8"))
        self.assertEqual(self.sources.count("loadLibrary"), 2)
        self.assertIn('System.loadLibrary("ghostwire")', self.native)
        self.assertIn('System.loadLibrary("ghostwire_jni")', self.native)
        on_create = self.service.split("void onCreate()", 1)[1].split("onStartCommand", 1)[0]
        self.assertNotIn("GhostWireNative", on_create)
        self.assertNotIn("startProxy", on_create)
        on_bind = self.service.split("IBinder onBind", 1)[1].split("void onDestroy", 1)[0]
        self.assertNotIn("startProxy", on_bind)
        self.assertNotIn("GhostWireNative", on_bind)
        self.assertIn("return START_NOT_STICKY;", self.service)
        self.assertEqual(self.service.count("return START_STICKY;"), 1)
        self.assertIn("getBoolean(KEY_ENABLED, false)", self.service)
        self.assertIn(".commit()", self.service)
        self.assertNotIn(".apply()", self.service)
        self.assertNotIn("setEnabled(this", self.activity)
        self.assertNotIn("isEnabled", self.activity)
        self.assertIn("FLAG_IMMUTABLE", self.service)
        activity_create = self.activity.split("void onCreate(", 1)[1].split("void onStart()", 1)[0]
        activity_start = self.activity.split("void onStart()", 1)[1].split("void onStop()", 1)[0]
        self.assertNotIn("startProxyService", activity_create)
        self.assertNotIn("startForegroundService", activity_create)
        self.assertIn("bindService", activity_start)
        self.assertNotIn("startService", activity_start)
        self.assertNotIn("startForegroundService", activity_start)
        self.assertEqual(self.activity.count("startProxyService();"), 2)
        callback = self.activity.split("onRequestPermissionsResult", 1)[1].split("private void ensureNotificationsAndStart", 1)[0]
        granted = callback.split("PERMISSION_GRANTED", 1)[1]
        self.assertIn("startProxyService();", granted.split("else", 1)[0])
        self.assertNotIn("startProxyService", granted.split("else", 1)[1])

    def test_config_is_checked_before_it_is_written_or_started(self):
        copy = self.service.split("File copyConfig(", 1)[1].split("byte[] readFully", 1)[0]
        self.assertLess(copy.index("ConfigGuard.requireLoopback"), copy.index("FileOutputStream"))
        self.assertLess(copy.index("new JSONObject"), copy.index("FileOutputStream"))
        self.assertIn("listen.host.equals(host)", copy)
        written = re.findall(r'new File\([^)]*\)', self.service)
        self.assertEqual(len(written), 5)
        self.assertEqual(written.count('new File(directory, "config.json")'), 2)
        self.assertEqual(written.count('new File(directory, "config.json.tmp")'), 2)
        self.assertEqual(written.count('new File(directory, "service.log")'), 1)
        self.assertEqual(self.service.count("getFilesDir()"), 3)
        delete = self.service.split("void deletePrivateFiles()", 1)[1].split("void ", 1)[0]
        self.assertNotIn("service.log", delete)
        self.assertIn("Context.MODE_PRIVATE", self.service)
        self.assertIn("deletePrivateFiles()", self.service.split("void stopProxy()", 1)[1].split("void releaseHandle", 1)[0])
        self.assertIn("setExecutable(false, false)", self.service)
        self.assertIn("setReadable(true, true)", self.service)
        self.assertIn("ConfigGuard.NOT_LOOPBACK.equals(error.getMessage())", self.service)
        self.assertNotIn("fail(error", self.service)
        self.assertNotIn("lastError = error", self.service)
        self.assertNotIn("android.util.Log", self.service)
        self.assertIn('dlopen("libghostwire.so", RTLD_NOW | RTLD_GLOBAL)', self.jni)
        self.assertEqual(re.findall(r'dlopen\(\s*"([^"]*)"', self.jni), ["libghostwire.so"])
        self.assertEqual(set(re.findall(r'dlsym\(g_lib,\s*"([^"]+)"\)', self.jni)), JNI_SYMBOLS)
        self.assertNotIn("ghostwire_proxy_create\"", self.jni)
        self.assertIn("path == NULL", self.jni)
        for token in ("system(", "popen(", "exec(", "fopen(", "mprotect(", "dl_iterate_phdr", "android_setsocknetwork"):
            self.assertNotIn(token, self.jni)

    def test_release_build_is_not_debuggable_and_packs_only_arm64(self):
        release = self.gradle.split("release {", 1)[1].split("}", 1)[0]
        self.assertIn("isDebuggable = false", release)
        self.assertNotIn("isDebuggable = true", release)
        self.assertIn('abiFilters += "arm64-v8a"', self.gradle)
        self.assertNotIn("armeabi", self.gradle)
        self.assertNotIn("x86", self.gradle)
        self.assertIn('ровно один bind_address', self.gradle)
        self.assertIn("слушает не loopback", self.gradle)
        self.assertIn("signingConfigs", self.gradle)
        self.assertIn("keystore.properties", self.gradle)
        self.assertIn('outputFileName = "GhostWire.apk"', self.gradle)
        self.assertIn("copyChangelog", self.gradle)

    def test_updates_open_the_release_page_without_java_network(self):
        docs = (APP / "java/com/momentics/ghostwire/AppDocs.java").read_text(encoding="utf-8")
        self.assertIn('REPOSITORY_URL = "https://github.com/PasaOpasen/GhostWire"', docs)
        self.assertIn(
            'https://github.com/PasaOpasen/GhostWire/releases/latest',
            docs,
        )
        self.assertNotIn("http://", docs)
        self.assertIn("AppDocs.LATEST_RELEASE_URL", self.activity)
        self.assertIn("AppDocs.REPOSITORY_URL", self.activity)
        self.assertIn("CHANGELOG.md", docs)
        self.assertIn("lastSeenVersion", self.activity)
        self.assertNotIn("HttpURLConnection", self.sources)
        self.assertTrue((ROOT / "CHANGELOG.md").is_file())
        changelog_ignored = subprocess.run(
            ["git", "check-ignore", "CHANGELOG.md"],
            cwd=ROOT,
            text=True,
            capture_output=True,
        )
        self.assertNotEqual(changelog_ignored.returncode, 0)
        ignored = subprocess.check_output(
            ["git", "check-ignore", "android/app/src/main/assets/CHANGELOG.md"],
            cwd=ROOT,
            text=True,
        )
        self.assertIn("CHANGELOG.md", ignored)
        for path in ("android/keystore.properties", "android/keystore/ghostwire-release.jks"):
            ignored_key = subprocess.check_output(["git", "check-ignore", path], cwd=ROOT, text=True)
            self.assertTrue(ignored_key.strip())

    def test_config_file_is_not_tracked_and_listens_on_loopback(self):
        tracked = subprocess.check_output(["git", "ls-files", "android/app/src/main/assets", "resources/config.json"], cwd=ROOT, text=True)
        self.assertNotIn("config.json", tracked)
        for path in ("resources/config.json", "android/app/src/main/assets/config.json"):
            ignored = subprocess.check_output(["git", "check-ignore", path], cwd=ROOT, text=True)
            self.assertIn("config.json", ignored)

        def pairs(items):
            names = [key for key, _ in items]
            if len(names) != len(set(names)):
                raise AssertionError("config has a duplicate key")
            return dict(items)

        text = CONFIG.read_text(encoding="utf-8")
        config = json.loads(text, object_pairs_hook=pairs)
        server = config["server"]
        host = server["bind_address"]
        port = server["port"]
        self.assertIn(host, {"127.0.0.1", "localhost", "::1"})
        link = "tg://socks?server=127.0.0.1&port=1080"
        self.assertIn(link, self.sources)
        self.assertEqual(port, 1080)
        self.assertEqual(text.count('"bind_address"'), 1)
        self.assertNotIn("tg://socks?server=0.0.0.0", self.sources)
        visible = "\n".join((
            self.activity,
            (APP / "res/values/strings.xml").read_text(encoding="utf-8"),
            (APP / "res/layout/activity_main.xml").read_text(encoding="utf-8"),
        ))
        addresses = set(re.findall(r"\b(?:\d{1,3}\.){3}\d{1,3}\b", visible))
        self.assertEqual(addresses, {"127.0.0.1"})

    def test_engine_is_the_pinned_android_arm64_library(self):
        digest = hashlib.sha256(ENGINE.read_bytes()).hexdigest()
        self.assertEqual(digest, ENGINE_SHA256)
        script = (ANDROID / "fetch-engine.sh").read_text(encoding="utf-8")
        self.assertIn(TARBALL_SHA256, script)
        self.assertIn("https://github.com/momentics/GhostWire.dist/", script)
        self.assertNotIn("http://", script)
        data, phdrs = parse_elf(ENGINE)
        self.assertNotIn(b"GLIBC", data)
        self.assertTrue(any(header["type"] == PT_GNU_RELRO for header in phdrs))
        self.assertFalse(any(header["type"] == PT_INTERP for header in phdrs))
        stack = [header for header in phdrs if header["type"] == PT_GNU_STACK]
        self.assertEqual(len(stack), 1)
        self.assertEqual(stack[0]["flags"] & PF_X, 0)
        for header in phdrs:
            if header["type"] != PT_LOAD:
                continue
            self.assertNotEqual(header["flags"] & (PF_W | PF_X), PF_W | PF_X)
            self.assertGreaterEqual(header["align"], 0x4000)
            self.assertEqual(header["align"] & (header["align"] - 1), 0)
        entries = dynamic_entries(data, phdrs)
        needed = [dynamic_string(data, phdrs, entries, value) for tag, value in entries if tag == DT_NEEDED]
        self.assertEqual(needed, ["libdl.so", "libm.so", "libc.so"])
        tags = {tag for tag, _ in entries}
        self.assertNotIn(DT_RPATH, tags)
        self.assertNotIn(DT_RUNPATH, tags)
        self.assertNotIn(DT_TEXTREL, tags)
        flags = dict(entries)
        bind_now = (flags.get(DT_FLAGS, 0) & DF_BIND_NOW) or (flags.get(DT_FLAGS_1, 0) & DF_1_NOW)
        self.assertTrue(bind_now)
        symbols = subprocess.check_output(["readelf", "-sW", str(ENGINE)], text=True)
        for name in EXPORTED_ENGINE_SYMBOLS:
            self.assertIn(name, symbols)
        self.assertNotIn("GLIBC", symbols)

    def test_host_policy_and_config_parser(self):
        HOST_OUT.mkdir(parents=True, exist_ok=True)
        sources = [
            APP / "java/com/momentics/ghostwire/LoopbackPolicy.java",
            APP / "java/com/momentics/ghostwire/ConfigGuard.java",
            APP / "java/com/momentics/ghostwire/ProxyState.java",
            APP / "java/com/momentics/ghostwire/ServiceReport.java",
            APP / "java/com/momentics/ghostwire/NetworkShift.java",
            APP / "java/com/momentics/ghostwire/ServerPort.java",
            APP / "java/com/momentics/ghostwire/DcAddressMap.java",
            APP / "java/com/momentics/ghostwire/SocksRelay.java",
            ANDROID / "host-test/LoopbackPolicyTest.java",
            ANDROID / "host-test/ConfigGuardTest.java",
            ANDROID / "host-test/ServiceReportTest.java",
            ANDROID / "host-test/NetworkShiftTest.java",
            ANDROID / "host-test/DcAddressMapTest.java",
            ANDROID / "host-test/ServerPortTest.java",
            ANDROID / "host-test/SocksRelayTest.java",
        ]
        subprocess.run(["javac", "--release", "17", "-d", str(HOST_OUT), *map(str, sources)], check=True)
        subprocess.run(["java", "-cp", str(HOST_OUT), "com.momentics.ghostwire.LoopbackPolicyTest"], check=True)
        subprocess.run(
            ["java", "-cp", str(HOST_OUT), "com.momentics.ghostwire.ConfigGuardTest", str(CONFIG)],
            check=True,
        )
        subprocess.run(["java", "-cp", str(HOST_OUT), "com.momentics.ghostwire.ServiceReportTest"], check=True)
        subprocess.run(["java", "-cp", str(HOST_OUT), "com.momentics.ghostwire.NetworkShiftTest"], check=True)
        subprocess.run(["java", "-cp", str(HOST_OUT), "com.momentics.ghostwire.DcAddressMapTest"], check=True)
        subprocess.run(["java", "-cp", str(HOST_OUT), "com.momentics.ghostwire.ServerPortTest", str(CONFIG)], check=True)
        subprocess.run(["java", "-cp", str(HOST_OUT), "com.momentics.ghostwire.SocksRelayTest"], check=True)


if __name__ == "__main__":
    unittest.main(verbosity=2)
