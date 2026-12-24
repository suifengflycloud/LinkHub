#!/usr/bin/env python3
"""
Cross-platform staging script for LinkHub Tauri 2 desktop bundles (macOS / Windows / Linux).
1. Copies the packaged Spring Boot fat JAR into desktop/src-tauri/resources/engine/linkhub-server.jar.
2. Uses JDK 21 `jlink` to build a minimal, self-contained JRE into desktop/src-tauri/resources/jre/
   so end users never need Java pre-installed.
"""
import os
import platform
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TARGET_DIR = ROOT / "backend" / "linkhub-server" / "target"
RESOURCES_DIR = ROOT / "desktop" / "src-tauri" / "resources"
ENGINE_DIR = RESOURCES_DIR / "engine"
JRE_DIR = RESOURCES_DIR / "jre"

# Verified minimal JDK 21 module set covering Spring Boot 3.4, Tomcat, HikariCP,
# all 10 JDBC drivers (incl. Oracle/Dameng/OceanBase/Kingbase), MongoDB, Lettuce,
# Java HttpClient, MINA SSHD, Aliyun OSS (JAXB/XML), Tencent COS, and BouncyCastle.
JLINK_MODULES = ",".join([
    "java.base",
    "java.compiler",
    "java.desktop",
    "java.instrument",
    "java.logging",
    "java.management",
    "java.naming",
    "java.net.http",
    "java.prefs",
    "java.rmi",
    "java.scripting",
    "java.security.jgss",
    "java.security.sasl",
    "java.sql",
    "java.sql.rowset",
    "java.transaction.xa",
    "java.xml",
    "jdk.crypto.cryptoki",
    "jdk.crypto.ec",
    "jdk.httpserver",
    "jdk.jfr",
    "jdk.management",
    "jdk.naming.dns",
    "jdk.unsupported",
    "jdk.zipfs",
])


def find_jlink() -> str:
    exe = "jlink.exe" if platform.system() == "Windows" else "jlink"
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / exe
        if candidate.exists():
            return str(candidate)
    found = shutil.which(exe)
    if not found:
        sys.exit("ERROR: `jlink` not found. Ensure JDK 21 is installed and JAVA_HOME is set.")
    return found


def find_fat_jar() -> Path:
    jars = [
        p for p in TARGET_DIR.glob("linkhub-server-*.jar")
        if not p.name.endswith(".original")
    ]
    if not jars:
        sys.exit(f"ERROR: No packaged linkhub-server JAR found in {TARGET_DIR}. Run `mvn package -DskipTests` first.")
    jars.sort(key=lambda p: p.stat().st_mtime, reverse=True)
    return jars[0]


def dir_size_mb(path: Path) -> float:
    total = sum(f.stat().st_size for f in path.rglob("*") if f.is_file())
    return total / (1024 * 1024)


def main() -> None:
    skip_jre = "--skip-jre" in sys.argv
    jar = find_fat_jar()
    ENGINE_DIR.mkdir(parents=True, exist_ok=True)
    dest_jar = ENGINE_DIR / "linkhub-server.jar"
    shutil.copy2(jar, dest_jar)
    print(f"[LinkHub Bundle] Copied engine JAR -> {dest_jar} ({dest_jar.stat().st_size / (1024 * 1024):.1f} MB)")

    if skip_jre:
        print("[LinkHub Bundle] Skipping jlink JRE creation (--skip-jre)")
        return

    if JRE_DIR.exists():
        shutil.rmtree(JRE_DIR)

    jlink = find_jlink()
    cmd = [
        jlink,
        "--add-modules", JLINK_MODULES,
        "--strip-debug",
        "--no-man-pages",
        "--no-header-files",
        "--compress=zip-6",
        "--output", str(JRE_DIR),
    ]
    print("[LinkHub Bundle] Running:", " ".join(cmd))
    subprocess.run(cmd, check=True)
    print(f"[LinkHub Bundle] Built custom JDK 21 JRE -> {JRE_DIR} ({dir_size_mb(JRE_DIR):.1f} MB)")


if __name__ == "__main__":
    main()
