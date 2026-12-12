#!/usr/bin/env python3
"""Validate the locally compiled software-only debug variant without building or installing an APK."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1] / "app" / "build"
generated = (root / "generated/source/buildConfig/debug/com/roulete/chastity/BuildConfig.java").read_text()
assert "APPLICATION_ID = \"com.roulete.chastity.debug\"" in generated
assert "BRIDGE_SOFTWARE_RUNTIME = true" in generated
manifest = ET.parse(root / "intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml").getroot()
ns = "{http://schemas.android.com/apk/res/android}"
assert manifest.get("package") == "com.roulete.chastity.debug"
permissions = {n.get(ns + "name") for n in manifest if n.tag.startswith("uses-permission")}
assert not any(name and any(component in name for component in ("BLUETOOTH", "UWB", "NFC", "ACCESS_FINE_LOCATION"))
               for name in permissions)
assert not any("bluetooth" in (n.get(ns + "name") or "").lower() for n in manifest.findall("uses-feature"))
launchers = []
for activity in manifest.findall("application/activity"):
    for intent in activity.findall("intent-filter"):
        actions = {n.get(ns + "name") for n in intent.findall("action")}
        categories = {n.get(ns + "name") for n in intent.findall("category")}
        if "android.intent.action.MAIN" in actions and "android.intent.category.LAUNCHER" in categories:
            launchers.append(activity.get(ns + "name"))
assert launchers == ["com.roulete.chastity.MainActivity"]

app = manifest.find("application")
assert app is not None and app.get(ns + "dataExtractionRules") == "@xml/bridge_software_data_extraction"
assert app.get(ns + "fullBackupContent") == "@xml/bridge_software_backup_rules"
resources = root.parent / "src/software/res/xml"
paths = {("database", "betalocker.db"), ("database", "betalocker.db-wal"), ("database", "betalocker.db-shm"),
         ("sharedpref", "roulete_store.xml")}
for name in ("bridge_software_data_extraction.xml", "bridge_software_backup_rules.xml"):
    access_rules = ET.parse(resources / name).getroot()
    channels = [access_rules] if access_rules.tag == "full-backup-content" else [
        access_rules.find("cloud-backup"), access_rules.find("device-transfer")]
    for channel in channels:
        assert channel is not None
        assert paths <= {(entry.get("domain"), entry.get("path")) for entry in channel.findall("exclude")}

classes = root / "tmp/kotlin-classes/debug/com/roulete/chastity"
assert (classes / "MainActivity.class").exists()
assert (classes / "LockBoxPanelKt.class").exists()
assert not list(classes.rglob("*LockBoxSession*"))
for class_file in classes.rglob("*.class"):
    data = class_file.read_bytes()
    assert not any(api in data for api in (b"android/bluetooth/", b"android/hardware/usb/", b"android/nfc/")), class_file
print("Software debug retains the normal launcher and package; merged hardware permissions and physical driver class references are absent; state is excluded from configured transfer channels.")
